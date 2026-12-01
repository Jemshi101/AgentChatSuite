package `in`.bleuphoenix.agentchat.cli

import com.google.gson.JsonParser
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import java.nio.charset.StandardCharsets
import kotlin.concurrent.thread

/**
 * Signs an agent's CLI in without a terminal: runs its sign-in [command] (`claude auth login`, `agent login`,
 * `agy acp --login`), which opens the browser or prints the sign-in address. If the browser shows a code instead of
 * finishing by itself, it's sent to the CLI with [sendCode]. Callbacks come on a background thread.
 */
class CliLogin(
    private val command: List<String>,
    private val workDir: String,
    private val onUrl: (String) -> Unit,
    private val onExit: (exitCode: Int, output: String) -> Unit,
) : Disposable {

    @Volatile
    private var process: Process? = null

    @Volatile
    private var cancelled = false

    fun start() {
        val started = cliCommand(command, workDir).withRedirectErrorStream(true).createProcess()
        process = started
        thread(name = "cli-login", isDaemon = true) {
            val output = StringBuilder()
            var urlSent = false
            // The prompt for a code doesn't end with a newline, so read what comes rather than whole lines.
            val reader = started.inputStream.bufferedReader(StandardCharsets.UTF_8)
            val buffer = CharArray(1024)
            while (true) {
                val read = reader.read(buffer)
                if (read < 0) break
                output.append(buffer, 0, read)
                if (!urlSent) signInUrl(output)?.let {
                    urlSent = true
                    onUrl(it)
                }
            }
            val exitCode = started.waitFor()
            if (!cancelled) onExit(exitCode, plain(output.toString()).trim())
        }
    }

    /** The code the browser shows after signing in, for the CLI's "Paste code here" prompt. */
    fun sendCode(code: String) {
        val stdin = process?.outputStream ?: return
        runCatching {
            stdin.write((code.trim() + "\n").toByteArray(StandardCharsets.UTF_8))
            stdin.flush()
        }.onFailure { LOG.warn("Could not send the sign-in code", it) }
    }

    override fun dispose() {
        cancelled = true
        process?.let { p ->
            runCatching { p.outputStream.close() }
            p.destroy()
        }
        process = null
    }

    companion object {
        private val LOG = logger<CliLogin>()
        private val URL = Regex("""https://\S+""")

        // Terminal escapes: OSC 8 hyperlinks (ESC ] 8 ;; url BEL) and colours (ESC [ ... m).
        private val ESCAPES = Regex("""\u001B]8;;[^\u0007\u001B]*(?:\u0007|\u001B\\)|\u001B\[[0-9;?]*[A-Za-z]""")

        /** The address the CLI printed for signing in, once it has been printed in full. */
        fun signInUrl(output: CharSequence): String? {
            val text = plain(output.toString())
            val match = URL.find(text) ?: return null
            // Complete once something follows it.
            return match.value.takeIf { match.range.last < text.lastIndex }
        }

        fun plain(text: String): String = ESCAPES.replace(text, "")

        /**
         * `claude auth status`: the signed-in account's email (or the auth method when there's none), null when not
         * signed in or the CLI can't be asked.
         */
        fun claudeAccount(workDir: String): String? = runCatching {
            val executable = ClaudeCli.findExecutable() ?: return null
            val status = JsonParser.parseString(output(listOf(executable, "auth", "status", "--json"), workDir)).asJsonObject
            if (status.get("loggedIn")?.asBoolean != true) return null
            status.get("email")?.takeIf { it.isJsonPrimitive }?.asString ?: status.get("authMethod")?.asString ?: "Claude"
        }.getOrNull()

        /** What [command] prints on stdout, without terminal escapes. */
        fun output(command: List<String>, workDir: String): String {
            val process = cliCommand(command, workDir).createProcess()
            val text = process.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            process.waitFor()
            return plain(text)
        }

        private fun cliCommand(args: List<String>, workDir: String) = GeneralCommandLine(args)
            .withWorkDirectory(workDir)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
            .withCharset(StandardCharsets.UTF_8)
    }
}

package `in`.bleuphoenix.agentchat.agent

import com.google.gson.JsonParser
import com.intellij.execution.configurations.GeneralCommandLine
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * A one-shot, text-only request to an agent's CLI in its print mode, for inline edits, Apply and commit messages
 * (see `InlineEditRunner`). The agent answers with text, which the plugin applies; it keeps no chat open.
 */
interface OneShot {
    /** The CLI's command line, or null when it isn't installed. [model] is only passed when it's this agent's. */
    fun commandLine(workDir: String, prompt: String, model: String?): GeneralCommandLine?

    /** Whether [commandLine] expects the prompt on stdin (else it's in the arguments). */
    val promptOnStdin: Boolean

    /** The reply text in the CLI's [output]; throws IOException with the CLI's message when it failed. */
    fun reply(output: String, exitCode: Int, stderr: String, failure: String): String

    /** What to say when the CLI isn't installed. */
    val missing: String

    companion object {
        fun command(args: List<String>, workDir: String): GeneralCommandLine = GeneralCommandLine(args)
            .withWorkDirectory(workDir)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
            .withCharset(StandardCharsets.UTF_8)

        /** `-p --output-format json`'s `{"result", "is_error"}`, as Claude Code and Cursor print it. */
        fun resultReply(output: String, exitCode: Int, stderr: String, failure: String): String {
            val json = runCatching { JsonParser.parseString(output.trim()).asJsonObject }.getOrNull()
            val result = json?.get("result")?.takeIf { it.isJsonPrimitive }?.asString
            if (json == null || json.get("is_error")?.asBoolean == true || result == null) {
                val message = result ?: stderr.trim().ifEmpty { output.trim() }.ifEmpty { "exit code $exitCode" }
                throw IOException("$failure: ${message.take(300)}")
            }
            return result
        }
    }
}

/** Cursor's `agent -p` in Ask mode (no edits or commands), the prompt on stdin. */
class CursorOneShot(private val executable: () -> String?) : OneShot {
    override fun commandLine(workDir: String, prompt: String, model: String?) = executable()?.let { exe ->
        OneShot.command(listOf(exe, "-p", "--output-format", "json", "--mode", "ask", "--trust"), workDir)
    }

    override val promptOnStdin = true
    override fun reply(output: String, exitCode: Int, stderr: String, failure: String) = OneShot.resultReply(output, exitCode, stderr, failure)
    override val missing = "Could not find the Cursor CLI (agent)."
}

/**
 * Antigravity's `agy -p=<prompt>`, which takes the prompt only as the flag's value, in its default mode: it asks
 * before edits and commands, which a print run can't grant. (Plan mode writes a plan instead of answering.) Its JSON
 * is `{"status", "response", "error"}`.
 */
/**
 * GitHub Copilot's `copilot -p <prompt>`. Not yet tried signed in: its JSON output's shape is unknown, so this reads
 * the plain text reply. Without an allow rule, its non-interactive mode denies every tool, so it can't change files.
 */
class CopilotOneShot(private val executable: () -> String?) : OneShot {
    override fun commandLine(workDir: String, prompt: String, model: String?) = executable()?.let { exe ->
        OneShot.command(listOf(exe, "-p", prompt, "--output-format", "text", "--no-color"), workDir)
    }

    override val promptOnStdin = false

    override fun reply(output: String, exitCode: Int, stderr: String, failure: String): String {
        val text = output.trim()
        if (exitCode != 0 || text.isEmpty()) {
            throw IOException("$failure: ${stderr.trim().ifEmpty { text }.ifEmpty { "exit code $exitCode" }.take(300)}")
        }
        return text
    }

    override val missing = "Could not find the GitHub Copilot CLI (copilot)."
}

/**
 * OpenAI Codex's `codex exec`, the prompt on stdin, in a read-only sandbox and keeping no session. Not yet tried
 * signed in: it reads the plain text Codex prints as its final message.
 */
class CodexOneShot(private val executable: () -> String?) : OneShot {
    override fun commandLine(workDir: String, prompt: String, model: String?) = executable()?.let { exe ->
        OneShot.command(
            listOf(exe, "exec", "--sandbox", "read-only", "--skip-git-repo-check", "--ephemeral", "--color", "never", "-"),
            workDir,
        )
    }

    override val promptOnStdin = true

    override fun reply(output: String, exitCode: Int, stderr: String, failure: String): String {
        val text = output.trim()
        if (exitCode != 0 || text.isEmpty()) {
            throw IOException("$failure: ${stderr.trim().lines().lastOrNull { it.isNotBlank() } ?: text.ifEmpty { "exit code $exitCode" }}".take(400))
        }
        return text
    }

    override val missing = "Could not find the Codex CLI (codex)."
}

class AntigravityOneShot(private val executable: () -> String?) : OneShot {
    override fun commandLine(workDir: String, prompt: String, model: String?) = executable()?.let { exe ->
        OneShot.command(listOf(exe, "--output-format", "json", "--disable-slash-commands", "-p=$prompt"), workDir)
    }

    override val promptOnStdin = false

    override fun reply(output: String, exitCode: Int, stderr: String, failure: String): String {
        val json = runCatching { JsonParser.parseString(output.trim().lines().last { it.startsWith("{") }).asJsonObject }.getOrNull()
        fun str(key: String) = json?.get(key)?.takeIf { it.isJsonPrimitive }?.asString
        val response = str("response")
        if (json == null || str("status") != "SUCCESS" || response == null) {
            val message = str("error")?.takeIf { it.isNotBlank() } ?: stderr.trim().ifEmpty { output.trim() }.ifEmpty { "exit code $exitCode" }
            throw IOException("$failure: ${message.take(300)}")
        }
        return response.trimEnd('\n')
    }

    override val missing = "Could not find the Antigravity CLI (agy)."
}

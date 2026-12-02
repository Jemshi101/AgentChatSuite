package `in`.bleuphoenix.agentchat.edit

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.backends.AgentBackends
import `in`.bleuphoenix.agentchat.cli.ClaudeBackend
import `in`.bleuphoenix.agentchat.settings.AgentChatSettings
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Asks an agent for an inline edit, an Apply or a commit message with a one-shot request in its CLI's print mode
 * ([`in`.bleuphoenix.agentchat.agent.OneShot]): Claude Code with no tools at all and no session, Cursor in Ask mode,
 * Antigravity in a mode that asks before any change. The agent only answers with text, which the plugin applies.
 */
object InlineEditRunner {
    private const val EDIT_FAILED = "The agent couldn't make the edit"

    /**
     * The reply text from [agent] (by default the one new chats use). [model] is Claude's model setting, used only for
     * Claude. Blocks until the reply arrives; [indicator]'s cancel stops the CLI. Throws IOException on failure.
     */
    fun run(
        workDir: String,
        prompt: String,
        model: String?,
        indicator: ProgressIndicator,
        failure: String = EDIT_FAILED,
        agent: AgentBackend = AgentBackends.byId(AgentChatSettings.options.agent),
    ): String {
        val oneShot = agent.oneShot
        val commandLine = oneShot.commandLine(workDir, prompt, model.takeIf { agent === ClaudeBackend })
            ?: throw IOException(oneShot.missing)
        val process = commandLine.createProcess()
        try {
            process.outputStream.use { if (oneShot.promptOnStdin) it.write(prompt.toByteArray(StandardCharsets.UTF_8)) }
            // Read output while waiting, so a full pipe can't stall the CLI.
            val output = StringBuilder()
            val reader = Thread {
                process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { output.append(it.readText()) }
            }.apply { isDaemon = true; start() }
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                if (indicator.isCanceled) throw ProcessCanceledException()
            }
            reader.join(2000)
            return oneShot.reply(output.toString(), process.exitValue(), process.errorStream.bufferedReader().readText(), failure)
        } finally {
            if (process.isAlive) process.destroy()
        }
    }
}

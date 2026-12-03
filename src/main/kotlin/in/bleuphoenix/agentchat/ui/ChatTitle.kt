package `in`.bleuphoenix.agentchat.ui

import com.intellij.openapi.application.PathManager
import java.io.File

/**
 * A short name for a chat, from its first message and the start of the reply, for agents that don't name chats
 * themselves (Claude Code through its SDK, GitHub Copilot, often Codex). Asked of the chat's own agent once, after
 * its first reply.
 */
object ChatTitle {

    /** Longest name kept; the tab ellipsizes long ones anyway. */
    private const val MAX_LENGTH = 60

    /**
     * Where the agent is asked for a name: a folder of its own, not the project, since some print modes keep a chat
     * for the folder they ran in (Copilot's), which would then show in the project's history.
     */
    fun workDir(): File = File(PathManager.getTempPath(), "agentchat-chat-names").apply { mkdirs() }

    fun prompt(message: String, reply: String): String = buildString {
        appendLine("Name this coding chat in 3 to 6 words, like a short headline (e.g. \"Fix login crash on rotation\").")
        appendLine("Reply with only the name: no quotes, no punctuation at the end, no explanation.")
        appendLine()
        appendLine("The user's first message:")
        appendLine(message.take(2_000))
        if (reply.isNotBlank()) {
            appendLine()
            appendLine("The start of the reply:")
            appendLine(reply.take(1_000))
        }
    }

    /** The name in the agent's [reply]: its first line, without quotes, markdown or a closing period; null if none. */
    fun clean(reply: String): String? {
        val line = reply.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        val name = line
            .removePrefix("Title:").removePrefix("Name:").trim()
            .trim('"', '\'', '`', '*', '#', '“', '”', ' ')
            .trimEnd('.', '!', '?', ':', ';', ',')
            .replace(Regex("\\s+"), " ")
            .trim()
        if (name.isEmpty()) return null
        return if (name.length <= MAX_LENGTH) name else name.take(MAX_LENGTH - 1).trimEnd() + "…"
    }

    /**
     * Whether the agent's [title] is just the chat's [firstMessage] (Codex and Copilot start with that), rather
     * than a name for it.
     */
    fun isJustTheMessage(title: String, firstMessage: String): Boolean {
        val t = title.trim().removeSuffix("…").removeSuffix("...").trim().lowercase()
        val m = firstMessage.trim().replace(Regex("\\s+"), " ").lowercase()
        return t.isEmpty() || m.startsWith(t) || t.startsWith(m)
    }
}

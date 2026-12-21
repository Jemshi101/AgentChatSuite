package `in`.bleuphoenix.agentchat.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import `in`.bleuphoenix.agentchat.agent.SlashCommand

/**
 * `/btw <question>`: a quick side question, as in Claude Code. It's answered by a separate one-shot run of the chat's
 * agent (no tools, no session) that reads the conversation so far; the chat's agent keeps working, never sees the
 * question, and the answer stays out of the conversation.
 */
object SideQuestions {
    const val COMMAND = "/btw"

    val SLASH = SlashCommand("btw", "Ask a quick side question; the agent keeps working and doesn't see it", "<question>")

    /** The question after `/btw` (empty when none was typed), or null when [text] isn't a `/btw`. */
    fun question(text: String): String? {
        val trimmed = text.trim()
        if (!trimmed.startsWith(COMMAND, ignoreCase = true)) return null
        val rest = trimmed.drop(COMMAND.length)
        if (rest.isNotEmpty() && !rest.first().isWhitespace()) return null
        return rest.trim()
    }

    /** The one-shot prompt: the conversation's latest part, then the question. */
    fun prompt(items: List<ChatItem>, question: String): String = buildString {
        append(
            "The user is asking a quick side question about the conversation below, in which an AI agent is working on " +
                "their project (it may still be working). Answer only the question, directly and briefly, from the " +
                "conversation and what you know. Don't continue the conversation's task, change files or run commands.\n\n",
        )
        append("<conversation>\n").append(transcript(items)).append("\n</conversation>\n\n")
        append("Side question: ").append(question)
    }

    /** The user's messages, the agent's replies and one line per tool call, keeping the latest [MAX_CHARS]. */
    fun transcript(items: List<ChatItem>): String {
        val parts = items.mapNotNull { item ->
            when (item) {
                is UserItem -> "User: ${item.text}"
                is AssistantTextItem -> item.text.takeIf { it.isNotBlank() }?.let { "Agent: $it" }
                is ToolItem -> {
                    val what = item.label ?: item.summary
                    val failed = if (item.status == ToolStatus.Failed) " (failed)" else ""
                    "[${item.name}: ${what.lineSequence().firstOrNull().orEmpty().take(200)}$failed]"
                }
                else -> null
            }
        }
        val kept = ArrayDeque<String>()
        var size = 0
        for (part in parts.asReversed()) {
            if (size + part.length > MAX_CHARS) {
                if (kept.isEmpty()) kept.addFirst(part.takeLast(MAX_CHARS))
                break
            }
            kept.addFirst(part)
            size += part.length + 2
        }
        if (kept.size < parts.size) kept.addFirst("(earlier messages left out)")
        return kept.joinToString("\n\n").ifEmpty { "(nothing yet)" }
    }

    private const val MAX_CHARS = 60_000
}

/** A `/btw` question shown above the message box, with its answer or error once the run ends. */
class SideQuestion(val key: String, val question: String) {
    var answer by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
}

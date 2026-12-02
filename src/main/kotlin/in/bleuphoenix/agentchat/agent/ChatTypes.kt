package `in`.bleuphoenix.agentchat.agent

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File

/** The model value that means "the agent's default". */
const val DEFAULT_MODEL = "default"

/**
 * A model the agent offers. [value] is what selecting it sends (Claude: `--model` and `set_model`); [effortLevels]
 * are the effort levels it supports, empty when it has none.
 */
data class ModelOption(
    val value: String,
    val displayName: String,
    val description: String,
    val resolvedModel: String?,
    val effortLevels: List<String> = emptyList(),
)

/** A slash command or skill the agent accepts as a message. */
data class SlashCommand(val name: String, val description: String, val argumentHint: String, val aliases: List<String> = emptyList())

/** One to-do's state. */
enum class TaskStatus { Pending, InProgress, Completed }

/** An MCP server's state in a chat: "connected", "failed", "needs-auth" or "pending", as the CLI reports it. */
data class McpStatus(val name: String, val status: String) {
    val connected: Boolean get() = status == "connected"
    val failed: Boolean get() = status == "failed"
    val needsAuth: Boolean get() = status == "needs-auth"

    companion object {
        /** The servers in `init`'s `mcp_servers` or `mcp_status`'s `mcpServers`. */
        fun list(servers: JsonArray): List<McpStatus> = servers
            .mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
            .mapNotNull { server ->
                val name = server.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                McpStatus(name, server.get("status")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
            }
    }
}

/**
 * An "Allow always" choice for a permission request: one of the Claude CLI's permission suggestions, or an ACP
 * agent's `allow_always` option. [scope] says what it saves and where, so the user knows what they're agreeing to.
 */
class AlwaysAllowOption(val label: String, val scope: String, val suggestion: JsonObject)

/** What the sign-in card says for the chat's agent: [alternative] is a second way to sign in, [takesCode] when the browser may show a code to paste. */
data class SignInText(
    val title: String,
    val description: String,
    val primary: String,
    val alternative: String? = null,
    val takesCode: Boolean = true,
) {
    companion object {
        val CLAUDE = SignInText(
            "Sign in to Claude",
            "Claude Code isn't signed in on this computer.",
            "Sign in with Claude",
            alternative = "Use an Anthropic Console account",
        )
    }
}

/**
 * A past chat with [agent] (an `AgentBackend` id). [file] is its transcript for Claude, which the chat can rename
 * and delete; null for agents that keep their own history (ACP's `session/list`). [updated] is epoch ms.
 */
data class SessionInfo(val id: String, val file: File?, val title: String, val updated: Long, val agent: String = "claude")

package `in`.bleuphoenix.agentchat.agent

import `in`.bleuphoenix.agentchat.cli.ClaudeSession

/** An agent the plugin can chat with: Claude Code now; ACP agents (Cursor, Antigravity, …) next. */
interface AgentBackend {
    /** Stable id, for settings and saved chats. */
    val id: String

    val displayName: String

    /** A new chat in [workDir]. The agent's process starts with the first message. */
    fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession
}

object ClaudeBackend : AgentBackend {
    override val id = "claude"
    override val displayName = "Claude Code"

    override fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession = ClaudeSession(workDir, listener)
}

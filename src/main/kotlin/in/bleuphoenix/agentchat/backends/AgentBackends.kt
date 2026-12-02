package `in`.bleuphoenix.agentchat.backends

import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.acp.AcpBackend
import `in`.bleuphoenix.agentchat.agent.acp.AntigravityProfile
import `in`.bleuphoenix.agentchat.agent.acp.CursorProfile
import `in`.bleuphoenix.agentchat.cli.ClaudeBackend

/** The agents the plugin offers, Claude Code first (and the default for an unknown id). */
object AgentBackends {
    val ALL: List<AgentBackend> = listOf(ClaudeBackend, AcpBackend(CursorProfile), AcpBackend(AntigravityProfile))

    fun byId(id: String?): AgentBackend = ALL.firstOrNull { it.id == id } ?: ClaudeBackend
}

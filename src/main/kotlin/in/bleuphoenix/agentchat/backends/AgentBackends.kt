package `in`.bleuphoenix.agentchat.backends

import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.acp.AcpBackend
import `in`.bleuphoenix.agentchat.agent.acp.AntigravityProfile
import `in`.bleuphoenix.agentchat.agent.acp.CodexProfile
import `in`.bleuphoenix.agentchat.agent.acp.CopilotProfile
import `in`.bleuphoenix.agentchat.agent.acp.CursorProfile
import `in`.bleuphoenix.agentchat.cli.ClaudeBackend

/** The agents the plugin offers, Claude Code first (and the default for an unknown id). */
object AgentBackends {
    val ALL: List<AgentBackend> =
        listOf(ClaudeBackend, AcpBackend(CursorProfile), AcpBackend(AntigravityProfile), AcpBackend(CodexProfile))

    /** Agents prepared but not yet tried signed in: not in the picker, reachable by id (`runIde -Pagent=copilot`). */
    private val UNTRIED: List<AgentBackend> = listOf(AcpBackend(CopilotProfile))

    fun byId(id: String?): AgentBackend = (ALL + UNTRIED).firstOrNull { it.id == id } ?: ClaudeBackend
}

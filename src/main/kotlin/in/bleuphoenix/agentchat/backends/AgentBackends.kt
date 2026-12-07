package `in`.bleuphoenix.agentchat.backends

import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.AgentPaths
import `in`.bleuphoenix.agentchat.agent.acp.AcpBackend
import `in`.bleuphoenix.agentchat.agent.acp.AntigravityProfile
import `in`.bleuphoenix.agentchat.agent.acp.CodexProfile
import `in`.bleuphoenix.agentchat.agent.acp.CopilotProfile
import `in`.bleuphoenix.agentchat.agent.acp.CursorProfile
import `in`.bleuphoenix.agentchat.cli.ClaudeBackend
import `in`.bleuphoenix.agentchat.settings.AgentChatSettings

/** The agents the plugin offers, Claude Code first (and the default for an unknown id). */
object AgentBackends {
    init {
        // The paths set in Settings, for the agents found through their profiles.
        AgentPaths.configured = { id -> AgentChatSettings.options.agentPaths[id] }
    }

    val ALL: List<AgentBackend> = listOf(
        ClaudeBackend,
        AcpBackend(CursorProfile),
        AcpBackend(AntigravityProfile),
        AcpBackend(CodexProfile),
        AcpBackend(CopilotProfile),
    )

    fun byId(id: String?): AgentBackend = ALL.firstOrNull { it.id == id } ?: ClaudeBackend

    /**
     * The agent new chats use: the one chosen in Settings or the chat's picker, else the first installed (Claude
     * Code when none is). Looks at the disk: call off the EDT.
     */
    fun forNewChats(): AgentBackend = AgentChatSettings.options.agent?.let(::byId) ?: firstInstalled() ?: ClaudeBackend

    /** The first agent whose CLI is found, in [ALL]'s order. Looks at the disk: call off the EDT. */
    fun firstInstalled(): AgentBackend? = ALL.firstOrNull { it.isInstalled() }
}

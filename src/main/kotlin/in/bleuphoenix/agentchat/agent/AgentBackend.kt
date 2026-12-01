package `in`.bleuphoenix.agentchat.agent

import `in`.bleuphoenix.agentchat.agent.acp.AcpHistory
import `in`.bleuphoenix.agentchat.agent.acp.AcpProfile
import `in`.bleuphoenix.agentchat.agent.acp.AcpSession
import `in`.bleuphoenix.agentchat.agent.acp.AntigravityProfile
import `in`.bleuphoenix.agentchat.agent.acp.CursorProfile
import `in`.bleuphoenix.agentchat.cli.ClaudeCli
import `in`.bleuphoenix.agentchat.cli.ClaudeSession
import `in`.bleuphoenix.agentchat.cli.CliLogin
import `in`.bleuphoenix.agentchat.ui.SignInText
import `in`.bleuphoenix.agentchat.history.ChatHistory
import `in`.bleuphoenix.agentchat.history.SessionInfo

/** An agent the plugin can chat with: Claude Code now; ACP agents (Cursor, Antigravity, …) next. */
interface AgentBackend {
    /** Stable id, for settings and saved chats. */
    val id: String

    val displayName: String

    /** A new chat in [workDir]. The agent's process starts with the first message. */
    fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession

    /** Past chats in [projectPath], newest first. Blocks: call off the EDT. */
    fun history(projectPath: String): List<SessionInfo>

    val signIn: AgentSignIn
}

object ClaudeBackend : AgentBackend {
    override val id = "claude"
    override val displayName = "Claude Code"

    override fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession = ClaudeSession(workDir, listener)

    override fun history(projectPath: String) = ChatHistory.list(projectPath)

    /** `claude auth login`, or `--console` for Anthropic Console billing; `claude auth status` names the account. */
    override val signIn = object : AgentSignIn(SignInText.CLAUDE) {
        override fun command(alternative: Boolean) =
            ClaudeCli.findExecutable()?.let { listOfNotNull(it, "auth", "login", "--console".takeIf { alternative }) }

        override fun account(workDir: String, output: String) = CliLogin.claudeAccount(workDir)
    }
}

/** An agent spoken to over ACP; [profile] says how it differs from the others. */
class AcpBackend(val profile: AcpProfile) : AgentBackend {
    override val id get() = profile.id
    override val displayName get() = profile.displayName

    override fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession = AcpSession(profile, workDir, listener)

    override fun history(projectPath: String) = AcpHistory(profile).list(projectPath)

    override val signIn get() = profile.signIn
}

object AgentBackends {
    val ALL: List<AgentBackend> = listOf(ClaudeBackend, AcpBackend(CursorProfile), AcpBackend(AntigravityProfile))

    fun byId(id: String?): AgentBackend = ALL.firstOrNull { it.id == id } ?: ClaudeBackend
}

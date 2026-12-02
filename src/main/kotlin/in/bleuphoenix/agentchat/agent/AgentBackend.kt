package `in`.bleuphoenix.agentchat.agent

import `in`.bleuphoenix.agentchat.agent.acp.AcpHistory
import `in`.bleuphoenix.agentchat.agent.acp.AcpProfile
import `in`.bleuphoenix.agentchat.agent.acp.AcpSession
import `in`.bleuphoenix.agentchat.agent.acp.AntigravityProfile
import `in`.bleuphoenix.agentchat.agent.acp.CursorProfile
import `in`.bleuphoenix.agentchat.cli.ClaudeCli
import `in`.bleuphoenix.agentchat.cli.ClaudeSession
import `in`.bleuphoenix.agentchat.cli.ClaudeMcpStore
import `in`.bleuphoenix.agentchat.cli.CliLogin
import `in`.bleuphoenix.agentchat.cli.CommandFolders
import `in`.bleuphoenix.agentchat.cli.McpStore
import `in`.bleuphoenix.agentchat.cli.RuleLayout
import `in`.bleuphoenix.agentchat.ui.SignInText
import `in`.bleuphoenix.agentchat.history.ChatHistory
import `in`.bleuphoenix.agentchat.history.SessionInfo

/** An agent the plugin can chat with: Claude Code now; ACP agents (Cursor, Antigravity, …) next. */
interface AgentBackend {
    /** Stable id, for settings and saved chats. */
    val id: String

    val displayName: String

    /** Whether its CLI is found. Looks at the disk: call off the EDT. */
    fun isInstalled(): Boolean

    /** How to install its CLI, for when it isn't. */
    val installHint: String

    /** A new chat in [workDir]. The agent's process starts with the first message. */
    fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession

    /** Past chats in [projectPath], newest first. Blocks: call off the EDT. */
    fun history(projectPath: String): List<SessionInfo>

    val signIn: AgentSignIn

    /** Its MCP servers, for the MCP Servers page. */
    val mcpStore: McpStore

    /** Where its custom commands are kept as files, for the Commands page; null when it has none to edit. */
    val commandFolders: CommandFolders?

    /** Where it reads its rules, for the Rules & Memory page; null for Claude Code's own (CLAUDE.md and memory). */
    val ruleLayout: RuleLayout?

    /** Text-only requests in its print mode: inline edits, Apply, commit messages. */
    val oneShot: OneShot
}

object ClaudeBackend : AgentBackend {
    override val id = "claude"
    override val displayName = "Claude Code"

    override fun isInstalled() = ClaudeCli.findExecutable() != null
    override val installHint = "Install Claude Code (claude.com/claude-code), or set its path in Settings → Tools → Agent Chat Suite."

    override fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession = ClaudeSession(workDir, listener)

    override fun history(projectPath: String) = ChatHistory.list(projectPath)

    /** `claude auth login`, or `--console` for Anthropic Console billing; `claude auth status` names the account. */
    override val signIn = object : AgentSignIn(SignInText.CLAUDE) {
        override fun command(alternative: Boolean) =
            ClaudeCli.findExecutable()?.let { listOfNotNull(it, "auth", "login", "--console".takeIf { alternative }) }

        override fun account(workDir: String, output: String) = CliLogin.claudeAccount(workDir)
    }

    override val mcpStore: McpStore = ClaudeMcpStore

    override val commandFolders: CommandFolders? = CommandFolders.CLAUDE

    override val ruleLayout: RuleLayout? = null

    override val oneShot: OneShot = ClaudeOneShot
}

/** An agent spoken to over ACP; [profile] says how it differs from the others. */
class AcpBackend(val profile: AcpProfile) : AgentBackend {
    override val id get() = profile.id
    override val displayName get() = profile.displayName

    override fun isInstalled() = profile.executable() != null
    override val installHint get() = profile.installHint

    override fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession = AcpSession(profile, workDir, listener)

    override fun history(projectPath: String) = AcpHistory(profile).list(projectPath)

    override val signIn get() = profile.signIn

    override val mcpStore get() = profile.mcpStore

    override val commandFolders get() = profile.commandFolders

    override val ruleLayout get() = profile.ruleLayout

    override val oneShot get() = profile.oneShot
}

object AgentBackends {
    val ALL: List<AgentBackend> = listOf(ClaudeBackend, AcpBackend(CursorProfile), AcpBackend(AntigravityProfile))

    fun byId(id: String?): AgentBackend = ALL.firstOrNull { it.id == id } ?: ClaudeBackend
}

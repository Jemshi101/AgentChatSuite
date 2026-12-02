package `in`.bleuphoenix.agentchat.agent

/**
 * An agent the plugin can chat with. Implementations: `ClaudeBackend` (Claude Code's stream-json) and `AcpBackend`
 * (Cursor, Antigravity over ACP); `AgentBackends` lists them.
 */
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

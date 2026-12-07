package `in`.bleuphoenix.agentchat.agent

/**
 * An agent the plugin can chat with. Implementations: `ClaudeBackend` (Claude Code's stream-json) and `AcpBackend`
 * (Cursor, Antigravity, Codex and Copilot over ACP); `AgentBackends` lists them.
 */
interface AgentBackend {
    /** Stable id, for settings and saved chats. */
    val id: String

    val displayName: String

    /** Its CLI: the path set in Settings, else where it's usually installed; null when not found. Looks at the disk. */
    fun executable(): String?

    /** Where its CLI is usually installed, whatever path Settings has (for a path not saved yet). Looks at the disk. */
    fun findExecutable(): String?

    /** Whether its CLI is found. Looks at the disk: call off the EDT. */
    fun isInstalled(): Boolean = executable() != null

    /** How to install its CLI, for when it isn't. */
    val installHint: String

    /** The command that installs its CLI, which the plugin can run for the user; null when it's installed by hand. */
    val installCommand: InstallCommand?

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

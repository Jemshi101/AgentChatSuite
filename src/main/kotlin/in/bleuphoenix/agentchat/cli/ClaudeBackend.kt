package `in`.bleuphoenix.agentchat.cli

import com.intellij.execution.configurations.GeneralCommandLine
import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.AgentSession
import `in`.bleuphoenix.agentchat.agent.AgentSignIn
import `in`.bleuphoenix.agentchat.agent.CommandFolders
import `in`.bleuphoenix.agentchat.agent.InstallCommand
import `in`.bleuphoenix.agentchat.agent.McpStore
import `in`.bleuphoenix.agentchat.agent.OneShot
import `in`.bleuphoenix.agentchat.agent.RuleLayout
import `in`.bleuphoenix.agentchat.agent.SignInText
import `in`.bleuphoenix.agentchat.history.ChatHistory
import `in`.bleuphoenix.agentchat.settings.AgentChatSettings

/** Claude Code, through its stream-json CLI (see docs/PROTOCOL.md). */
object ClaudeBackend : AgentBackend {
    override val id = "claude"
    override val displayName = "Claude Code"

    override fun executable() = ClaudeCli.findExecutable()
    override fun findExecutable() = ClaudeCli.findExecutable(null)
    override val installHint = "Install Claude Code (claude.com/claude-code), or set its path in Settings → Tools → Agent Chat Suite."
    override val installCommand = InstallCommand(
        posix = "curl -fsSL https://claude.ai/install.sh | bash",
        windows = "irm https://claude.ai/install.ps1 | iex",
    )

    override fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession = ClaudeSession(workDir, listener)

    override fun history(projectPath: String) = ChatHistory.list(projectPath)

    /** `claude auth login`, or `--console` for Anthropic Console billing; `claude auth status` names the account. */
    override val signIn = object : AgentSignIn(SignInText.CLAUDE) {
        override fun command(alternative: Boolean) =
            ClaudeCli.findExecutable()?.let { listOfNotNull(it, "auth", "login", "--console".takeIf { alternative }) }

        override fun account(workDir: String, output: String) = ClaudeCli.account(workDir)
    }

    override val mcpStore: McpStore = ClaudeMcpStore

    override val commandFolders: CommandFolders? = CustomCommands.FOLDERS

    override val ruleLayout: RuleLayout? = null

    override val oneShot: OneShot = ClaudeOneShot
}

/**
 * Claude Code's `claude -p` with no tools at all (no built-in tools, no MCP servers) and no session kept, the prompt
 * on stdin; the Instruction files setting applies as in chats.
 */
object ClaudeOneShot : OneShot {
    override fun commandLine(workDir: String, prompt: String, model: String?): GeneralCommandLine? {
        val executable = ClaudeCli.findExecutable() ?: return null
        val args = mutableListOf(
            executable, "-p",
            "--output-format", "json",
            "--tools", "",
            "--strict-mcp-config",
            "--no-session-persistence",
        )
        if (model != null) args += listOf("--model", model)
        return OneShot.command(args, workDir).also {
            InstructionFiles.apply(it, workDir, AgentChatSettings.options.instructionFiles, null)
        }
    }

    override val promptOnStdin = true
    override fun reply(output: String, exitCode: Int, stderr: String, failure: String) = OneShot.resultReply(output, exitCode, stderr, failure)
    override val missing = "Could not find the claude CLI. Set its path in Settings → Tools → Agent Chat Suite."
}

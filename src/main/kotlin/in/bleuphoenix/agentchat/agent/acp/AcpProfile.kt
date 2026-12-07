package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonObject
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AgentPaths
import `in`.bleuphoenix.agentchat.agent.InstallCommand
import `in`.bleuphoenix.agentchat.agent.AgentSignIn
import `in`.bleuphoenix.agentchat.agent.AntigravityOneShot
import `in`.bleuphoenix.agentchat.agent.CliLogin
import `in`.bleuphoenix.agentchat.agent.CodexOneShot
import `in`.bleuphoenix.agentchat.agent.CommandFolders
import `in`.bleuphoenix.agentchat.agent.CopilotOneShot
import `in`.bleuphoenix.agentchat.agent.CursorOneShot
import `in`.bleuphoenix.agentchat.agent.Executables
import `in`.bleuphoenix.agentchat.agent.JsonMcpStore
import `in`.bleuphoenix.agentchat.agent.McpStore
import `in`.bleuphoenix.agentchat.agent.OneShot
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import `in`.bleuphoenix.agentchat.agent.RuleLayout
import `in`.bleuphoenix.agentchat.agent.SignInText
import java.io.File

/**
 * What differs between ACP agents: how to start them, their modes, effort and plans (see docs/PROTOCOL-acp.md).
 * The protocol itself is [AcpSession]'s.
 */
abstract class AcpProfile(val id: String, val displayName: String) {

    /**
     * The agent's executable: the path set in Settings (only that one, when set, as for Claude Code), else
     * [findExecutable]; null when it isn't installed.
     */
    fun executable(): String? {
        val configured = AgentPaths.configured(id)?.trim()
        if (!configured.isNullOrEmpty()) return configured.replaceFirst("~", System.getProperty("user.home")).takeIf { File(it).canExecute() }
        return findExecutable()
    }

    /** Where the agent's executable usually is, whatever path Settings has. */
    abstract fun findExecutable(): String?

    /** The command that installs it, which the plugin can run for the user. */
    open val installCommand: InstallCommand? = null

    /** Arguments that start its ACP server. */
    abstract val arguments: List<String>

    /** What to tell the user when the agent isn't installed or signed in. */
    abstract val installHint: String
    abstract val signInHint: String

    /** Signing in from the chat's sign-in card. */
    abstract val signIn: AgentSignIn

    /** Its MCP servers, for the MCP Servers page. */
    abstract val mcpStore: McpStore

    /** Where its custom commands are kept as files; null when it has none (Antigravity's are skills). */
    open val commandFolders: CommandFolders? = null

    /** Where it reads its rules, for the Rules & Memory page. */
    abstract val ruleLayout: RuleLayout

    /** Text-only requests in its CLI's print mode. */
    abstract val oneShot: OneShot

    /** The agent's mode id for the chat's [mode]. */
    abstract fun modeFor(mode: PermissionMode): String

    /** The mode a plan is built in. */
    abstract fun buildMode(autoAcceptEdits: Boolean): String

    /** Client capabilities added to `initialize` for this agent only (others may reject fields they don't know). */
    open val clientCapabilities: JsonObject? = null

    /** Whether it forks a session at a message's cursor (`cursor_update`, `session/fork`), so Edit and Retry work. */
    open val forksAtMessages: Boolean = false

    /** Text appended to the agent's system prompt when a session starts (`systemPrompt`, append mode), or null. */
    open val systemPrompt: String? = null

    /** `session/set_config_option` values that go with the chat's [mode] (Codex's `collaboration_mode`). */
    open fun modeOptions(mode: PermissionMode): Map<String, String> = emptyMap()

    /** The `session/set_config_option` id that picks the model; null to use `session/set_model`. */
    open val modelOption: String? = null

    /** The `session/set_config_option` id of the effort setting, and its value for the chat's [level]. */
    open val effortOption: String? = null
    open fun effortValue(level: String): String = level

    /** A plan the agent presented in its own request [method] (Cursor's `cursor/create_plan`), or null. */
    open fun planRequest(method: String, params: JsonObject): AgentEvent.PlanProposed? = null

    /** The answer to the agent's plan request. */
    open fun planAnswer(accepted: Boolean): JsonObject = JsonObject()

    /** Extension requests that only need an empty answer (notices sent with an id). */
    open val noticeRequests: Set<String> = emptySet()

    /** Whether [path] is a plan the agent writes as a file (Antigravity's `implementation_plan.md`). */
    open fun isPlanFile(path: String): Boolean = false

    /** The message that asks the agent to build an approved [plan]. */
    open fun buildPrompt(plan: String): String =
        "The plan is approved. Implement it as written below, including any edits I made to it. Don't edit the plan " +
            "itself.\n\n$plan"

    /**
     * The first of [paths] that exists (`~` is the home folder, `%LOCALAPPDATA%` Windows' local app data, where its
     * installers put CLIs: an IDE already running doesn't see the PATH they extend), else one of [onPath] on the PATH.
     */
    protected fun firstExecutable(vararg paths: String, onPath: List<String> = emptyList()): String? =
        paths.mapNotNull(::expand).firstOrNull { File(it).isFile && File(it).canExecute() }
            ?: onPath.firstNotNullOfOrNull { Executables.findInPath(it) }

    private fun expand(path: String): String? {
        val home = path.replaceFirst("~", System.getProperty("user.home"))
        if (!home.startsWith("%LOCALAPPDATA%")) return home
        val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() } ?: return null
        return local + home.removePrefix("%LOCALAPPDATA%")
    }
}

/** Cursor's `agent acp`. Writes files and runs commands itself; asks only for what its allowlist doesn't allow. */
object CursorProfile : AcpProfile("cursor", "Cursor") {
    override fun findExecutable() = firstExecutable(
        "~/.local/bin/agent", "~/.local/bin/cursor-agent",
        "%LOCALAPPDATA%\\cursor-agent\\agent.cmd", "%LOCALAPPDATA%\\cursor-agent\\cursor-agent.cmd",
        onPath = listOf("agent", "cursor-agent"),
    )
    override val arguments = listOf("acp")
    override val installHint = "Install the Cursor CLI."
    override val installCommand = InstallCommand(
        posix = "curl https://cursor.com/install -fsS | bash",
        windows = "irm 'https://cursor.com/install?win32=true' | iex",
    )
    override val signInHint = "Run `agent login` in a terminal to sign in to Cursor."

    /** `agent login` opens the browser and finishes once signed in there; `agent status` names the account. */
    override val signIn = object : AgentSignIn(
        SignInText("Sign in to Cursor", "The Cursor CLI isn't signed in on this computer.", "Sign in with Cursor", takesCode = false),
    ) {
        override fun command(alternative: Boolean) = executable()?.let { listOf(it, "login") }
        override fun account(workDir: String, output: String) =
            executable()?.let { runCatching { accountIn(CliLogin.output(listOf(it, "status"), workDir)) }.getOrNull() }
    }

    override val mcpStore = JsonMcpStore(
        "Cursor",
        userFile = { File(System.getProperty("user.home"), ".cursor/mcp.json") },
        projectFile = { File(it, ".cursor/mcp.json") },
        projectLabel = ".cursor/mcp.json",
    )

    override val commandFolders = CommandFolders.CURSOR
    override val ruleLayout = RuleLayout.CURSOR
    override val oneShot = CursorOneShot(::executable)

    /** The account in `agent status`'s "✓ Logged in as …". */
    fun accountIn(status: String): String? = Regex("""Logged in as (\S+)""").find(status)?.groupValues?.get(1)

    override fun modeFor(mode: PermissionMode) = when (mode.id) {
        "plan" -> "plan"
        "ask" -> "ask"
        else -> "agent"
    }

    override fun buildMode(autoAcceptEdits: Boolean) = "agent"

    override fun planRequest(method: String, params: JsonObject): AgentEvent.PlanProposed? {
        if (method != "cursor/create_plan") return null
        val plan = params.get("plan")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        val name = params.get("name")?.takeIf { it.isJsonPrimitive }?.asString
        // The card's title comes from the plan's first heading; Cursor's name is the better one when it has none.
        val text = if (name != null && !plan.trimStart().startsWith("#")) "# $name\n\n$plan" else plan
        return AgentEvent.PlanProposed("", text, null, params)
    }

    override fun planAnswer(accepted: Boolean) = JsonObject().apply {
        add("outcome", JsonObject().apply { addProperty("outcome", if (accepted) "accepted" else "rejected") })
    }

    override val noticeRequests = setOf("cursor/update_todos", "cursor/task", "cursor/generate_image")
}

/**
 * Antigravity's `agy acp`. The editor's own `agy` (in `.antigravity/antigravity/bin`) launches the editor, not the
 * agent, and is often first on the PATH, so the CLI's install location is checked first and the editor's skipped.
 */
object AntigravityProfile : AcpProfile("antigravity", "Antigravity") {
    override fun findExecutable() = firstExecutable("~/.local/bin/agy", "%LOCALAPPDATA%\\agy\\bin\\agy.exe")
        ?: Executables.findInPath("agy")?.takeUnless { it.contains(".antigravity") }

    override val arguments = listOf("acp")
    override val installHint = "Install the Antigravity CLI."
    override val installCommand = InstallCommand(
        posix = "curl -fsSL https://antigravity.google/cli/install.sh | bash",
        windows = "irm https://antigravity.google/cli/install.ps1 | iex",
    )
    override val signInHint = "Run `~/.local/bin/agy acp --login` in a terminal to sign in to Antigravity."

    /** `agy acp --login` prints a Google sign-in address, reads the code the page shows, and names the account. */
    override val signIn = object : AgentSignIn(
        SignInText("Sign in to Antigravity", "The Antigravity CLI isn't signed in on this computer.", "Sign in with Google"),
    ) {
        override fun command(alternative: Boolean) = executable()?.let { listOf(it, "acp", "--login") }
        override fun account(workDir: String, output: String) = accountIn(output)
    }

    /** The CLI's global servers (its built-in guide: agy-customizations/docs/mcp_servers.md); not the editor's. */
    override val mcpStore = JsonMcpStore(
        "Antigravity",
        userFile = { File(System.getProperty("user.home"), ".gemini/config/mcp_config.json") },
    )

    override val ruleLayout = RuleLayout.ANTIGRAVITY
    override val oneShot = AntigravityOneShot(::executable)

    /** The account in the sign-in's last line, "Logged in as ….". */
    fun accountIn(output: String): String? =
        Regex("""^Logged in as (.+?)\.?\s*$""", RegexOption.MULTILINE).find(output)?.groupValues?.get(1)

    override fun modeFor(mode: PermissionMode) = when (mode.id) {
        "plan" -> "plan"
        "acceptEdits" -> "accept-edits"
        "auto" -> "auto"
        // Ask and Debug run in default, which asks before each edit and command: the chat declines them in Ask.
        "ask", PermissionMode.DEBUG -> "default"
        else -> "default"
    }

    override fun buildMode(autoAcceptEdits: Boolean) = if (autoAcceptEdits) "accept-edits" else "default"

    override val modelOption = "model"
    override val effortOption = "thought_level"
    override fun effortValue(level: String) = if (level == "max") "xhigh" else level

    override fun isPlanFile(path: String) =
        path.replace('\\', '/').let { it.contains("/antigravity-cli/brain/") && it.endsWith("/implementation_plan.md") }
}

/**
 * GitHub Copilot's `copilot --acp`. Prepared from its start-up handshake and its own help (docs/PROTOCOL-acp.md),
 * not yet from a signed-in session: its modes, models, effort and plan flow are guesses until one is recorded, so it
 * isn't offered in the agent picker yet (`./gradlew runIde -Pagent=copilot` tries it).
 */
object CopilotProfile : AcpProfile("copilot", "GitHub Copilot") {
    override fun findExecutable() = firstExecutable("/opt/homebrew/bin/copilot", "/usr/local/bin/copilot", onPath = listOf("copilot"))
    override val arguments = listOf("--acp")
    override val installHint = "Install the GitHub Copilot CLI with npm (it comes with Node.js), with a Copilot plan that allows the CLI."
    override val installCommand = "npm install -g @github/copilot".let { InstallCommand(it, it, needsNpm = true) }
    override val signInHint = "Run `copilot login` in a terminal to sign in to GitHub Copilot."

    /** `copilot login` signs in in the browser and catches the result itself, as Cursor's does: no code to paste. */
    override val signIn = object : AgentSignIn(
        SignInText("Sign in to GitHub Copilot", "The GitHub Copilot CLI isn't signed in on this computer.", "Sign in with GitHub", takesCode = false),
    ) {
        override fun command(alternative: Boolean) = executable()?.let { listOf(it, "login") }

        // What it prints once signed in isn't recorded yet; it exits 0 only when it succeeded.
        override fun account(workDir: String, output: String) = accountIn(output) ?: "GitHub"
    }

    /** "Signed in as …" or "Logged in as …", if the sign-in names the account. */
    fun accountIn(output: String): String? =
        Regex("""(?:Signed|Logged) in(?: to GitHub)? as @?([^\s.]+)""").find(output)?.groupValues?.get(1)

    /**
     * `copilot mcp` reads `~/.copilot/mcp-config.json` and, in a project, `.mcp.json` or `.github/mcp.json`; the
     * project's servers go in `.github/mcp.json`, since `.mcp.json` is Claude Code's too. Entries without `type` and
     * `tools` read as `http` / `local` with all tools, as Cursor's do.
     */
    override val mcpStore = JsonMcpStore(
        "GitHub Copilot",
        userFile = { File(System.getProperty("user.home"), ".copilot/mcp-config.json") },
        projectFile = { File(it, ".github/mcp.json") },
        projectLabel = ".github/mcp.json",
    )

    override val ruleLayout = RuleLayout.COPILOT
    override val oneShot = CopilotOneShot(::executable)

    override val modelOption = "model"

    /**
     * Copilot's modes are `…/session-modes#agent`, `#plan` and `#autopilot`. Autopilot runs everything without
     * asking, so it's never picked: Agent asks before edits and commands, and the plugin answers for the auto modes.
     */
    override fun modeFor(mode: PermissionMode) = if (mode.id == "plan") PLAN else AGENT

    override fun buildMode(autoAcceptEdits: Boolean) = AGENT

    /** In Plan, Copilot writes its plan to `~/.copilot/session-state/<session>/plan.md`. */
    override fun isPlanFile(path: String) =
        Regex("""[/\\]\.copilot[/\\]session-state[/\\][^/\\]+[/\\]plan\.md$""").containsMatchIn(path)

    private const val MODES = "https://agentclientprotocol.com/protocol/session-modes"
    const val AGENT = "$MODES#agent"
    const val PLAN = "$MODES#plan"
}

/**
 * OpenAI Codex through the `codex-acp` adapter (agentclientprotocol/codex-acp), which runs `codex app-server`
 * (docs/PROTOCOL-acp.md). Its modes are sandboxes: `read-only` refuses edits (the chat's Ask), `workspace-write`
 * edits freely, `agent` ("Auto review", its default) asks only for what it judges unsafe; never `agent-full-access`.
 * Plans come through the `collaboration_mode` option and end in an "Implement this plan?" permission request. The
 * adapter also offers forking and titling sessions, not used yet.
 */
object CodexProfile : AcpProfile("codex", "OpenAI Codex") {
    override fun findExecutable() =
        firstExecutable("/opt/homebrew/bin/codex-acp", "/usr/local/bin/codex-acp", onPath = listOf("codex-acp"))

    override val installCommand =
        "npm install -g @openai/codex @agentclientprotocol/codex-acp".let { InstallCommand(it, it, needsNpm = true) }

    /** The codex CLI itself, for signing in, MCP servers and print mode. */
    fun codex() = firstExecutable("/opt/homebrew/bin/codex", "/usr/local/bin/codex", onPath = listOf("codex"))

    override val arguments = emptyList<String>()
    override val installHint = "Install the Codex CLI and its ACP adapter with npm (it comes with Node.js)."
    override val signInHint = "Run `codex login` in a terminal to sign in to Codex."

    /** `codex login` signs in with ChatGPT in the browser and catches the result itself; `codex login status` says how. */
    override val signIn = object : AgentSignIn(
        SignInText("Sign in to Codex", "The Codex CLI isn't signed in on this computer.", "Sign in with ChatGPT", takesCode = false),
    ) {
        override fun command(alternative: Boolean) = codex()?.let { listOf(it, "login") }
        override fun account(workDir: String, output: String) =
            codex()?.let { runCatching { accountIn(CliLogin.output(listOf(it, "login", "status"), workDir)) }.getOrNull() }
    }

    /** How `codex login status` says it's signed in ("Logged in using ChatGPT"), or null for "Not logged in". */
    fun accountIn(status: String): String? = Regex("""Logged in using (.+)""").find(status)?.groupValues?.get(1)?.trim()

    override val mcpStore = CodexMcpStore(::codex)
    override val ruleLayout = RuleLayout.CODEX
    override val oneShot = CodexOneShot(::codex)

    override fun modeFor(mode: PermissionMode) = when (mode.id) {
        "ask" -> "read-only"
        "acceptEdits" -> "workspace-write"
        // Codex has no mode that asks before every edit; Auto review asks for what it judges unsafe.
        else -> "agent"
    }

    override fun modeOptions(mode: PermissionMode) = mapOf("collaboration_mode" to if (mode.id == "plan") "plan" else "default")

    /** `session.cursors`: the adapter then announces a cursor before each message, which `session/fork` takes. */
    override val clientCapabilities = JsonObject().apply { add("session", JsonObject().apply { add("cursors", JsonObject()) }) }
    override val forksAtMessages = true

    /** Codex often edits with sed or python; only its apply_patch edits say what changed, for the IDE's review. */
    override val systemPrompt =
        "You are running inside an IDE that reviews each file change you make. Make every file edit with apply_patch, " +
            "never with shell commands (sed, perl, python, echo or cat redirection), so the user can review it."

    override fun buildMode(autoAcceptEdits: Boolean) = if (autoAcceptEdits) "workspace-write" else "agent"

    override val modelOption = "model"

    /** The chat's effort levels are Codex's own (low … max). */
    override val effortOption = "reasoning_effort"
}

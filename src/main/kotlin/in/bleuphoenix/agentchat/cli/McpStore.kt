package `in`.bleuphoenix.agentchat.cli

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Where an agent keeps its MCP servers, for the MCP Servers page. Calls that change or check servers can block: make
 * them off the EDT. Changes return an error to show, or null.
 */
interface McpStore {
    /** Scopes a server can be saved in, and how the page names them. */
    val scopes: List<McpScope>
    fun scopeLabel(scope: McpScope): String

    val transports: List<McpTransport>

    /** API keys go to the keychain, with a variable in the config ([McpKeys]); else they're saved as typed. */
    val usesKeychain: Boolean

    /** OAuth sign-in and settings for HTTP servers. */
    val oauth: Boolean

    /** Whether the page can check that each server connects. */
    val checksStatus: Boolean

    /** The page's note on where changes go. */
    val note: String

    fun read(workDir: String?): List<McpServer>

    /** Adds [server], replacing [replacing] (the server as it was). [key] is a new API key for the keychain. */
    fun save(workDir: String?, server: McpServer, replacing: McpServer?, key: String?, clientSecret: String?): String?

    fun remove(workDir: String?, server: McpServer): String?

    fun signIn(workDir: String?, server: McpServer): String? = "Not supported."
    fun signOut(workDir: String?, server: McpServer): String? = "Not supported."
    fun statuses(workDir: String?): Map<String, String> = emptyMap()
}

/** Claude Code's servers, changed with `claude mcp`, with API keys in the keychain. */
object ClaudeMcpStore : McpStore {
    override val scopes = McpScope.entries
    override fun scopeLabel(scope: McpScope) = scope.label
    override val transports = McpTransport.entries
    override val usesKeychain = true
    override val oauth = true
    override val checksStatus = true
    override val note =
        "Saved with the claude CLI as soon as you change them; chats started afterwards use them. API keys are kept in " +
            "the system keychain and the config holds <code>\${${McpKeys.variable("NAME")}}</code> instead. To use such a " +
            "server from claude in a terminal, set that variable there."

    override fun read(workDir: String?) = McpServers.read(workDir)

    override fun save(workDir: String?, server: McpServer, replacing: McpServer?, key: String?, clientSecret: String?) = withCli { exe ->
        val before = read(workDir)
        val variable = McpKeys.variable(server.name)
        if (variable in McpKeys.referencedBy(server)) {
            // A new key, or the one already saved (under the old name, after a rename).
            val value = key ?: McpKeys.get(variable) ?: replacing?.let { McpKeys.get(McpKeys.variable(it.name)) }
            if (value != null) McpKeys.set(variable, value)
        }
        McpServers.save(exe, workDir, server, replacing, clientSecret).also { if (it == null) forgetUnusedKeys(workDir, before) }
    }

    override fun remove(workDir: String?, server: McpServer) = withCli { exe ->
        val before = read(workDir)
        McpServers.remove(exe, workDir, server).also { if (it == null) forgetUnusedKeys(workDir, before) }
    }

    override fun signIn(workDir: String?, server: McpServer) = withCli { McpServers.login(it, workDir, server) }
    override fun signOut(workDir: String?, server: McpServer) = withCli { McpServers.logout(it, workDir, server) }
    override fun statuses(workDir: String?) = ClaudeCli.findExecutable()?.let { McpServers.statuses(it, workDir) }.orEmpty()

    /** Takes keys out of the keychain once no server refers to them. */
    private fun forgetUnusedKeys(workDir: String?, before: List<McpServer>) {
        val used = read(workDir).flatMap(McpKeys::referencedBy).toSet()
        (before.flatMap(McpKeys::referencedBy).toSet() - used).forEach { McpKeys.set(it, null) }
    }

    private fun withCli(work: (String) -> String?): String? =
        ClaudeCli.findExecutable()?.let(work) ?: "Couldn't find claude; set its path on the Agent Chat Suite page."
}

/**
 * An agent's `mcpServers` JSON files, edited directly (Cursor's `mcp.json`, Antigravity's `mcp_config.json`): a
 * server is `{"command", "args", "env"}` or `{"url", "headers"}`. Other keys in the files are kept.
 */
class JsonMcpStore(
    private val agent: String,
    private val userFile: () -> File,
    /** The project's file, for agents that have one. */
    private val projectFile: ((String) -> File)? = null,
    private val projectLabel: String = "",
) : McpStore {
    override val scopes = listOfNotNull(McpScope.USER, McpScope.PROJECT.takeIf { projectFile != null })
    override fun scopeLabel(scope: McpScope) = if (scope == McpScope.PROJECT) projectLabel else "All projects"
    override val transports = listOf(McpTransport.HTTP, McpTransport.STDIO)
    override val usesKeychain = false
    override val oauth = false
    override val checksStatus = false
    override val note: String
        get() = "Saved in $agent's own config (<code>${userFile().path.replace(System.getProperty("user.home"), "~")}</code>" +
            (if (projectFile != null) " or the project's <code>$projectLabel</code>" else "") +
            ") as soon as you change them; new $agent chats use them. API keys are saved there as typed."

    override fun read(workDir: String?): List<McpServer> =
        scopes.flatMap { scope ->
            val file = file(scope, workDir) ?: return@flatMap emptyList()
            servers(parse(file), scope)
        }

    override fun save(workDir: String?, server: McpServer, replacing: McpServer?, key: String?, clientSecret: String?): String? =
        runCatching {
            replacing?.let { old -> edit(old.scope, workDir) { it.remove(old.name) } }
            edit(server.scope, workDir) { it.add(server.name, entry(server)) }
            null
        }.getOrElse { it.message ?: it.toString() }

    override fun remove(workDir: String?, server: McpServer): String? =
        runCatching { edit(server.scope, workDir) { it.remove(server.name) }; null }.getOrElse { it.message ?: it.toString() }

    private fun file(scope: McpScope, workDir: String?): File? = when (scope) {
        McpScope.PROJECT -> workDir?.let { projectFile?.invoke(it) }
        else -> userFile()
    }

    private fun edit(scope: McpScope, workDir: String?, change: (JsonObject) -> Unit) {
        val file = file(scope, workDir) ?: error("No project is open.")
        val config = parse(file) ?: JsonObject()
        val servers = config.getAsJsonObject("mcpServers") ?: JsonObject().also { config.add("mcpServers", it) }
        change(servers)
        file.parentFile?.mkdirs()
        file.writeText(PRETTY.toJson(config) + "\n", StandardCharsets.UTF_8)
    }

    companion object {
        private val PRETTY = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

        fun parse(file: File): JsonObject? =
            if (!file.isFile) null else runCatching { JsonParser.parseString(file.readText()).asJsonObject }.getOrNull()

        /** Servers without a type: a `url` is a streamable HTTP server here, not SSE as in Claude Code's config. */
        fun servers(config: JsonObject?, scope: McpScope): List<McpServer> =
            config?.getAsJsonObject("mcpServers")?.entrySet().orEmpty()
                .mapNotNull { (name, json) ->
                    val entry = json.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val server = McpServer.fromJson(name, scope, entry) ?: return@mapNotNull null
                    if (!entry.has("type") && server.transport == McpTransport.SSE) server.copy(transport = McpTransport.HTTP) else server
                }
                .sortedBy { it.name.lowercase() }

        fun entry(server: McpServer): JsonObject = JsonObject().apply {
            if (server.transport == McpTransport.STDIO) {
                addProperty("command", server.command)
                add("args", JsonArray().apply { server.args.forEach(::add) })
                if (server.env.isNotEmpty()) add("env", JsonObject().apply { server.env.forEach(::addProperty) })
            } else {
                addProperty("url", server.url)
                if (server.headers.isNotEmpty()) add("headers", JsonObject().apply { server.headers.forEach(::addProperty) })
            }
        }
    }
}

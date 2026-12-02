package `in`.bleuphoenix.agentchat.agent

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.charset.StandardCharsets

/** Where an MCP server is configured, as `claude mcp add --scope` takes it; other agents use a subset. */
enum class McpScope(val cli: String, val label: String) {
    USER("user", "All projects"),
    LOCAL("local", "This project, only me"),
    PROJECT("project", "This project, shared in .mcp.json"),
}

enum class McpTransport(val cli: String, val label: String) {
    HTTP("http", "HTTP"),
    SSE("sse", "SSE"),
    STDIO("stdio", "Command (stdio)"),
}

/**
 * OAuth settings for an HTTP or SSE server (its `oauth` entry), for servers that don't register clients on their own
 * or need particular scopes. The client secret isn't here: the CLI keeps it in its own secure storage.
 */
data class McpOAuth(
    val clientId: String = "",
    val callbackPort: Int? = null,
    val scopes: String = "",
    val authServerMetadataUrl: String = "",
) {
    val isEmpty: Boolean get() = clientId.isBlank() && callbackPort == null && scopes.isBlank() && authServerMetadataUrl.isBlank()

    fun toJson(): JsonObject = JsonObject().apply {
        if (clientId.isNotBlank()) addProperty("clientId", clientId)
        callbackPort?.let { addProperty("callbackPort", it) }
        if (scopes.isNotBlank()) addProperty("scopes", scopes)
        if (authServerMetadataUrl.isNotBlank()) addProperty("authServerMetadataUrl", authServerMetadataUrl)
    }

    companion object {
        fun fromJson(json: JsonObject?): McpOAuth? {
            json ?: return null
            fun str(key: String) = json.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            return McpOAuth(
                clientId = str("clientId"),
                callbackPort = json.get("callbackPort")?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull(),
                scopes = str("scopes"),
                authServerMetadataUrl = str("authServerMetadataUrl"),
            ).takeUnless { it.isEmpty }
        }
    }
}

/**
 * An MCP server as an agent's config holds it. For Claude, an API key kept in the keychain appears in [headers] or
 * [env] as `${AGENT_CHAT_MCP_<NAME>}` (see McpKeys).
 */
data class McpServer(
    val name: String,
    val scope: McpScope,
    val transport: McpTransport,
    val url: String = "",
    val command: String = "",
    val args: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val env: Map<String, String> = emptyMap(),
    val oauth: McpOAuth? = null,
) {
    /** Servers that can sign in with OAuth: HTTP and SSE ones. */
    val canSignIn: Boolean get() = transport != McpTransport.STDIO

    val target: String get() = if (transport == McpTransport.STDIO) (listOf(command) + args).joinToString(" ") else url

    /** The JSON `claude mcp add-json` takes. */
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("type", transport.cli)
        if (transport == McpTransport.STDIO) {
            addProperty("command", command)
            add("args", JsonArray().apply { args.forEach(::add) })
            if (env.isNotEmpty()) add("env", JsonObject().apply { env.forEach(::addProperty) })
        } else {
            addProperty("url", url)
            if (headers.isNotEmpty()) add("headers", JsonObject().apply { headers.forEach(::addProperty) })
            oauth?.takeUnless { it.isEmpty }?.let { add("oauth", it.toJson()) }
        }
    }

    companion object {
        /** A server from a config's `mcpServers` entry; null for kinds this page doesn't edit (WebSocket, SDK). */
        fun fromJson(name: String, scope: McpScope, json: JsonObject): McpServer? {
            val transport = when (json.get("type")?.takeIf { it.isJsonPrimitive }?.asString) {
                "http" -> McpTransport.HTTP
                "sse" -> McpTransport.SSE
                "stdio" -> McpTransport.STDIO
                null -> if (json.has("command")) McpTransport.STDIO else if (json.has("url")) McpTransport.SSE else return null
                else -> return null
            }
            fun strings(key: String) = json.getAsJsonObject(key)?.entrySet()?.associate { it.key to it.value.asString }.orEmpty()
            return McpServer(
                name = name,
                scope = scope,
                transport = transport,
                url = json.get("url")?.asString.orEmpty(),
                command = json.get("command")?.asString.orEmpty(),
                args = json.getAsJsonArray("args")?.map { it.asString }.orEmpty(),
                headers = strings("headers"),
                env = strings("env"),
                oauth = if (transport == McpTransport.STDIO) null else McpOAuth.fromJson(json.getAsJsonObject("oauth")),
            )
        }
    }
}

/**
 * Where an agent keeps its MCP servers, for the MCP Servers page. Calls that change or check servers can block: make
 * them off the EDT. Changes return an error to show, or null.
 */
interface McpStore {
    /** Scopes a server can be saved in, and how the page names them. */
    val scopes: List<McpScope>
    fun scopeLabel(scope: McpScope): String

    val transports: List<McpTransport>

    /** API keys go to the keychain, with a variable in the config (McpKeys); else they're saved as typed. */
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

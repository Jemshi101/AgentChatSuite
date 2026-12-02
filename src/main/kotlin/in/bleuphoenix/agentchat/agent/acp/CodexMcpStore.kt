package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import `in`.bleuphoenix.agentchat.agent.McpScope
import `in`.bleuphoenix.agentchat.agent.McpServer
import `in`.bleuphoenix.agentchat.agent.McpStore
import `in`.bleuphoenix.agentchat.agent.McpTransport
import `in`.bleuphoenix.agentchat.agent.OneShot
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Codex's MCP servers, kept in `~/.codex/config.toml` and changed with `codex mcp` (`list --json`, `add`, `remove`).
 * An HTTP server's bearer token comes from an environment variable; the page shows it as the header
 * `Authorization: Bearer ${VAR}`, and Codex takes no other headers.
 */
class CodexMcpStore(private val codex: () -> String?) : McpStore {
    override val scopes = listOf(McpScope.USER)
    override fun scopeLabel(scope: McpScope) = "All projects"
    override val transports = listOf(McpTransport.HTTP, McpTransport.STDIO)
    override val usesKeychain = false
    override val oauth = false
    override val checksStatus = false
    override val note =
        "Saved with the codex CLI (<code>codex mcp</code>) in <code>~/.codex/config.toml</code> as soon as you change " +
            "them; new Codex chats use them. For an HTTP server's token, write <code>Authorization: Bearer \${VARIABLE}</code>: " +
            "Codex reads the token from that environment variable."

    override fun read(workDir: String?): List<McpServer> {
        val output = run(workDir, "mcp", "list", "--json") ?: return emptyList()
        return servers(output)
    }

    override fun save(workDir: String?, server: McpServer, replacing: McpServer?, key: String?, clientSecret: String?): String? {
        val args = addArguments(server).getOrElse { return it.message }
        if (replacing != null) runChecked(workDir, "mcp", "remove", replacing.name)?.let { return it }
        val error = runChecked(workDir, *args.toTypedArray())
        // Put the old one back rather than lose it.
        if (error != null && replacing != null) addArguments(replacing).getOrNull()?.let { runChecked(workDir, *it.toTypedArray()) }
        return error
    }

    override fun remove(workDir: String?, server: McpServer): String? = runChecked(workDir, "mcp", "remove", server.name)

    /** Runs `codex <args>`; its stdout, or null when it failed. */
    private fun run(workDir: String?, vararg args: String): String? = runCatching {
        val exe = codex() ?: return null
        val process = OneShot.command(listOf(exe, *args), workDir ?: System.getProperty("user.home")).createProcess()
        process.outputStream.close()
        val text = process.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) || process.exitValue() != 0) null else text
    }.getOrNull()

    /** Runs `codex <args>`; its error, or null when it worked. */
    private fun runChecked(workDir: String?, vararg args: String): String? = runCatching {
        val exe = codex() ?: return "Couldn't find the codex CLI."
        val process = OneShot.command(listOf(exe, *args), workDir ?: System.getProperty("user.home"))
            .withRedirectErrorStream(true).createProcess()
        process.outputStream.close()
        val text = process.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) "codex didn't finish in $TIMEOUT_SECONDS s."
        else if (process.exitValue() != 0) text.trim().ifEmpty { "codex exited with ${process.exitValue()}" }
        else null
    }.getOrElse { it.message ?: it.toString() }

    companion object {
        private const val TIMEOUT_SECONDS = 30L
        private val BEARER = Regex("""^Bearer \$\{([A-Za-z_][A-Za-z0-9_]*)}$""")

        /** `codex mcp list --json`'s servers. */
        fun servers(json: String): List<McpServer> {
            val list = runCatching { JsonParser.parseString(json).asJsonArray }.getOrNull() ?: return emptyList()
            return list.mapNotNull { element ->
                val entry = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val name = entry.string("name") ?: return@mapNotNull null
                val transport = entry.get("transport")?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                when (transport.string("type")) {
                    "stdio" -> McpServer(
                        name, McpScope.USER, McpTransport.STDIO,
                        command = transport.string("command").orEmpty(),
                        args = transport.strings("args"),
                        env = transport.map("env"),
                    )
                    "streamable_http" -> McpServer(
                        name, McpScope.USER, McpTransport.HTTP,
                        url = transport.string("url").orEmpty(),
                        headers = transport.map("http_headers") +
                            listOfNotNull(transport.string("bearer_token_env_var")?.let { "Authorization" to "Bearer \${$it}" }),
                    )
                    else -> null
                }
            }.sortedBy { it.name.lowercase() }
        }

        /** The `codex mcp add` arguments for [server]; fails for headers Codex can't take. */
        fun addArguments(server: McpServer): Result<List<String>> {
            val args = mutableListOf("mcp", "add", server.name)
            if (server.transport == McpTransport.STDIO) {
                server.env.forEach { (key, value) -> args += listOf("--env", "$key=$value") }
                args += "--"
                args += server.command
                args += server.args
                return Result.success(args)
            }
            args += listOf("--url", server.url)
            for ((name, value) in server.headers) {
                val variable = BEARER.matchEntire(value.trim())?.groupValues?.get(1)
                if (!name.equals("Authorization", ignoreCase = true) || variable == null) {
                    return Result.failure(IllegalArgumentException(
                        "Codex takes only a bearer token from an environment variable: write Authorization: Bearer \${VARIABLE}.",
                    ))
                }
                args += listOf("--bearer-token-env-var", variable)
            }
            return Result.success(args)
        }

        private fun JsonObject.string(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString
        private fun JsonObject.strings(key: String) = (get(key) as? JsonArray)?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString }.orEmpty()
        private fun JsonObject.map(key: String): Map<String, String> = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
            ?.entrySet()?.mapNotNull { (k, v) -> v.takeIf { it.isJsonPrimitive }?.let { k to it.asString } }?.toMap().orEmpty()
    }
}

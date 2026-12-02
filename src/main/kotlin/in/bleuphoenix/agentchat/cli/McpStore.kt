package `in`.bleuphoenix.agentchat.cli

// Moved to the agent API; the old names stay for the settings pages.
typealias McpStore = `in`.bleuphoenix.agentchat.agent.McpStore
typealias JsonMcpStore = `in`.bleuphoenix.agentchat.agent.JsonMcpStore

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

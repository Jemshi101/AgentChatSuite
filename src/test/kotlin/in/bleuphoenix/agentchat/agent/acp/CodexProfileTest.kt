package `in`.bleuphoenix.agentchat.agent.acp

import `in`.bleuphoenix.agentchat.agent.McpScope
import `in`.bleuphoenix.agentchat.agent.McpServer
import `in`.bleuphoenix.agentchat.agent.McpTransport
import `in`.bleuphoenix.agentchat.agent.RuleLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What was learned of OpenAI Codex's CLI 0.172 without signing in: its MCP servers, sign-in status and print mode. */
class CodexProfileTest {

    @get:Rule
    val dirs = TemporaryFolder()

    /** `codex mcp list --json` after `codex mcp add` of a command and a URL with a bearer token variable. */
    private val listed = """
        [{"name":"local-one","enabled":true,"disabled_reason":null,
          "transport":{"type":"stdio","command":"npx","args":["-y","some-server"],"env":{"K":"v"},"env_vars":[],"cwd":null},
          "startup_timeout_sec":null,"tool_timeout_sec":null,"auth_status":"unsupported"},
         {"name":"remote-one","enabled":true,"disabled_reason":null,
          "transport":{"type":"streamable_http","url":"https://example.com/mcp","bearer_token_env_var":"MY_TOKEN",
                       "http_headers":null,"env_http_headers":null,"http_headers_helper":null},
          "startup_timeout_sec":null,"tool_timeout_sec":null,"auth_status":"bearer_token"}]
    """.trimIndent()

    @Test
    fun `MCP servers are read from codex mcp list, the bearer token variable as a header`() {
        val servers = CodexMcpStore.servers(listed)

        assertEquals(listOf("local-one", "remote-one"), servers.map { it.name })
        val local = servers.first()
        assertEquals(McpTransport.STDIO, local.transport)
        assertEquals(listOf("-y", "some-server"), local.args)
        assertEquals(mapOf("K" to "v"), local.env)
        val remote = servers.last()
        assertEquals(McpTransport.HTTP, remote.transport)
        assertEquals("Bearer \${MY_TOKEN}", remote.headers["Authorization"])
    }

    @Test
    fun `saving turns them back into codex mcp add arguments`() {
        val servers = CodexMcpStore.servers(listed)
        assertEquals(
            listOf("mcp", "add", "local-one", "--env", "K=v", "--", "npx", "-y", "some-server"),
            CodexMcpStore.addArguments(servers.first()).getOrThrow(),
        )
        assertEquals(
            listOf("mcp", "add", "remote-one", "--url", "https://example.com/mcp", "--bearer-token-env-var", "MY_TOKEN"),
            CodexMcpStore.addArguments(servers.last()).getOrThrow(),
        )
        val plainHeader = McpServer("x", McpScope.USER, McpTransport.HTTP, url = "https://x", headers = mapOf("X-Key" to "abc"))
        assertTrue("Codex takes no other headers", CodexMcpStore.addArguments(plainHeader).isFailure)
    }

    @Test
    fun `login status says how it's signed in`() {
        assertEquals("ChatGPT", CodexProfile.accountIn("Logged in using ChatGPT\n"))
        assertNull(CodexProfile.accountIn("Not logged in\n"))
    }

    @Test
    fun `rules are AGENTS md up to the repository and in the Codex folder`() {
        val repo = dirs.newFolder("repo").apply { File(this, ".git").mkdirs() }
        File(repo, "AGENTS.md").writeText("repo\n")
        val module = File(repo, "app").apply { mkdirs() }
        val files = RuleLayout.CODEX.list(module.path).filter { it.exists }.map { it.file.canonicalFile }
        assertTrue(files.toString(), File(repo, "AGENTS.md").canonicalFile in files)
        assertEquals(File(module, "AGENTS.md"), RuleLayout.CODEX.targets(module.path).first().second)
    }

    @Test
    fun `print mode reads the prompt from stdin in a read-only sandbox`() {
        val command = CodexProfile.oneShot.commandLine("/tmp", "Fix it", model = null) ?: return // not installed here
        val args = command.parametersList.list
        assertEquals(listOf("exec", "--sandbox", "read-only"), args.take(3))
        assertEquals("-", args.last())
        assertTrue(CodexProfile.oneShot.promptOnStdin)
    }
}

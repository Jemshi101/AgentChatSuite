package `in`.bleuphoenix.agentchat.cli

import com.google.gson.JsonParser
import `in`.bleuphoenix.agentchat.agent.JsonMcpStore
import `in`.bleuphoenix.agentchat.agent.McpScope
import `in`.bleuphoenix.agentchat.agent.McpServer
import `in`.bleuphoenix.agentchat.agent.McpTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Cursor's and Antigravity's MCP files, edited in place (`mcp.json`, `mcp_config.json`). */
class JsonMcpStoreTest {

    @get:Rule
    val dirs = TemporaryFolder()

    private val user by lazy { File(dirs.root, "home/.cursor/mcp.json") }
    private val project by lazy { File(dirs.root, "project").apply { mkdirs() } }
    private val store by lazy { JsonMcpStore("Cursor", { user }, { File(it, ".cursor/mcp.json") }, ".cursor/mcp.json") }

    @Test
    fun `servers are read from both files, a url without a type being HTTP`() {
        user.parentFile.mkdirs()
        user.writeText("""{"mcpServers": {"dart": {"command": "dart", "args": ["mcp-server"]}, "docs": {"url": "https://docs.example.com/mcp"}}}""")
        File(project, ".cursor").mkdirs()
        File(project, ".cursor/mcp.json").writeText("""{"mcpServers": {"team": {"url": "https://team.example.com/mcp", "headers": {"Authorization": "Bearer t"}}}}""")

        val servers = store.read(project.path)

        assertEquals(listOf("dart", "docs", "team"), servers.map { it.name })
        assertEquals(McpTransport.HTTP, servers.single { it.name == "docs" }.transport)
        assertEquals(McpScope.PROJECT, servers.single { it.name == "team" }.scope)
        assertEquals("Bearer t", servers.single { it.name == "team" }.headers["Authorization"])
    }

    @Test
    fun `saving keeps the file's other settings and writes the agent's own shape`() {
        user.parentFile.mkdirs()
        user.writeText("""{"theme": "dark", "mcpServers": {"old": {"command": "old-server"}}}""")
        val server = McpServer("tracker", McpScope.USER, McpTransport.HTTP, url = "https://t.example.com/mcp", headers = mapOf("Authorization" to "Bearer k"))

        assertNull(store.save(project.path, server, null, key = null, clientSecret = null))

        val config = JsonParser.parseString(user.readText()).asJsonObject
        assertEquals("dark", config.get("theme").asString)
        val entry = config.getAsJsonObject("mcpServers").getAsJsonObject("tracker")
        assertEquals("https://t.example.com/mcp", entry.get("url").asString)
        assertFalse("no Claude-style type", entry.has("type"))
        assertEquals("Bearer k", entry.getAsJsonObject("headers").get("Authorization").asString)
        assertTrue(config.getAsJsonObject("mcpServers").has("old"))
    }

    @Test
    fun `editing can rename and move a server, and removing deletes it`() {
        val first = McpServer("local", McpScope.USER, McpTransport.STDIO, command = "npx", args = listOf("-y", "srv"), env = mapOf("KEY" to "v"))
        store.save(project.path, first, null, null, null)
        val moved = first.copy(name = "shared", scope = McpScope.PROJECT)

        assertNull(store.save(project.path, moved, first, null, null))
        assertEquals(listOf("shared" to McpScope.PROJECT), store.read(project.path).map { it.name to it.scope })
        val entry = JsonParser.parseString(File(project, ".cursor/mcp.json").readText()).asJsonObject
            .getAsJsonObject("mcpServers").getAsJsonObject("shared")
        assertEquals(listOf("-y", "srv"), entry.getAsJsonArray("args").map { it.asString })
        assertEquals("v", entry.getAsJsonObject("env").get("KEY").asString)

        assertNull(store.remove(project.path, moved))
        assertTrue(store.read(project.path).isEmpty())
    }

    @Test
    fun `an agent without a project file offers only all projects`() {
        val antigravity = JsonMcpStore("Antigravity", { File(dirs.root, "home/.gemini/config/mcp_config.json") })
        assertEquals(listOf(McpScope.USER), antigravity.scopes)
        assertTrue(antigravity.note.contains("mcp_config.json"))
    }
}

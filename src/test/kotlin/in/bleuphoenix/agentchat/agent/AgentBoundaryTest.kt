package `in`.bleuphoenix.agentchat.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The agent API (`agent`) and the ACP client (`agent.acp`) stand on their own: they don't use the chat's UI, its
 * settings, history or the Claude Code adapter (`cli`), so another UI or a separate Gradle module could take them as
 * they are. Agents are wired together in `backends`.
 */
class AgentBoundaryTest {

    private val root = File("src/main/kotlin/in/bleuphoenix/agentchat")
    private val forbidden = listOf("ui", "cli", "settings", "history", "edit", "ide", "review", "plan", "vcs", "voice", "mermaid", "backends")
    private val import = Regex("""^import `in`\.bleuphoenix\.agentchat\.([a-z]+)\.""", RegexOption.MULTILINE)

    @Test
    fun `agent and agent-acp import nothing from the rest of the plugin`() {
        val files = File(root, "agent").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("found the sources", files.size > 10)
        val crossings = files.flatMap { file ->
            import.findAll(file.readText()).map { it.groupValues[1] }.filter { it in forbidden }.map { "${file.relativeTo(root)} imports $it" }
        }
        assertEquals(emptyList<String>(), crossings)
    }

    @Test
    fun `the agent API doesn't depend on the ACP client`() {
        val api = File(root, "agent").listFiles { f -> f.isFile && f.extension == "kt" }.orEmpty()
        val uses = api.filter { it.readText().contains("import `in`.bleuphoenix.agentchat.agent.acp.") }.map { it.name }
        assertEquals(emptyList<String>(), uses)
    }
}

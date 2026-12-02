package `in`.bleuphoenix.agentchat.agent.acp

import `in`.bleuphoenix.agentchat.agent.RuleLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What was learned of GitHub Copilot's CLI without signing in: its rule files, MCP files and print mode. */
class CopilotProfileTest {

    @get:Rule
    val dirs = TemporaryFolder()

    @Test
    fun `rules are the files copilot instruction list reports`() {
        val repo = dirs.newFolder("repo").apply { File(this, ".git").mkdirs() }
        File(repo, ".github/instructions").mkdirs()
        File(repo, ".github/copilot-instructions.md").writeText("ci\n")
        File(repo, "CLAUDE.md").writeText("claude\n")
        File(repo, ".github/instructions/kotlin.instructions.md").writeText("---\napplyTo: \"**/*.kt\"\n---\nkotlin\n")

        val files = RuleLayout.COPILOT.list(repo.path).filter { it.exists }.map { it.file.relativeToOrNull(repo)?.path ?: it.file.name }

        assertTrue(files.toString(), ".github/copilot-instructions.md" in files)
        assertTrue(files.toString(), "CLAUDE.md" in files)
        assertTrue(files.toString(), ".github/instructions/kotlin.instructions.md" in files)
        assertEquals("Add Rule writes to .github/copilot-instructions.md", File(repo, ".github/copilot-instructions.md"), RuleLayout.COPILOT.targets(repo.path).first().second)
    }

    @Test
    fun `project MCP servers go in github mcp json, not Claude's mcp json`() {
        assertEquals(".github/mcp.json", CopilotProfile.mcpStore.scopeLabel(`in`.bleuphoenix.agentchat.agent.McpScope.PROJECT))
    }

    @Test
    fun `modes are Copilot's URL ids, and never autopilot`() {
        val modes = `in`.bleuphoenix.agentchat.agent.PermissionMode.CHOICES
        assertEquals("https://agentclientprotocol.com/protocol/session-modes#plan", CopilotProfile.modeFor(modes.first { it.id == "plan" }))
        modes.filter { it.id != "plan" }.forEach { assertEquals(it.id, CopilotProfile.AGENT, CopilotProfile.modeFor(it)) }
        assertEquals(CopilotProfile.AGENT, CopilotProfile.buildMode(true))
    }

    @Test
    fun `its plan file is in the session's state folder`() {
        assertTrue(CopilotProfile.isPlanFile("/Users/me/.copilot/session-state/5fdde1ce-e38c/plan.md"))
        assertFalse(CopilotProfile.isPlanFile("/Users/me/project/plan.md"))
    }

    @Test
    fun `the sign-in names the account when it says so`() {
        assertEquals("octocat", CopilotProfile.accountIn("Signed in as octocat"))
        assertEquals("octocat", CopilotProfile.accountIn("✓ Logged in to GitHub as @octocat."))
        assertNull(CopilotProfile.accountIn("Waiting for authorization…"))
    }

    @Test
    fun `print mode passes the prompt in the flag and reads plain text`() {
        val command = CopilotProfile.oneShot.commandLine("/tmp", "Fix it", model = null) ?: return // not installed here
        val args = command.parametersList.list
        assertEquals("Fix it", args[args.indexOf("-p") + 1])
        assertFalse(CopilotProfile.oneShot.promptOnStdin)
        assertEquals("println(\"Hello\")", CopilotProfile.oneShot.reply("println(\"Hello\")\n", 0, "", "Failed"))
    }
}

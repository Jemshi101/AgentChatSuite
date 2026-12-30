package `in`.bleuphoenix.agentchat.settings

import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.table.TableView
import com.intellij.util.ui.UIUtil
import `in`.bleuphoenix.agentchat.agent.RuleLayout
import `in`.bleuphoenix.agentchat.cli.CommandScope
import `in`.bleuphoenix.agentchat.cli.CustomCommand
import java.io.File

/**
 * The Commands and Rules & Memory pages build headless and list what they find, never the real ~/.claude. They open on
 * the agent for new chats, set here.
 */
class CommandsAndRulesConfigurableTest : BasePlatformTestCase() {

    // Read in setUp: the IDE's test application may not exist yet when the class is made (after plain JUnit tests).
    private var savedAgent: String? = null

    override fun setUp() {
        super.setUp()
        savedAgent = AgentChatSettings.options.agent
    }

    override fun tearDown() {
        try {
            AgentChatSettings.options.agent = savedAgent
        } finally {
            super.tearDown()
        }
    }

    fun `test the commands page lists project and user commands`() {
        AgentChatSettings.options.agent = "claude"
        val user = FileUtil.createTempDirectory("user-commands", null)
        File(user, "prefix.md").writeText("---\ndescription: use _get prefix\n---\n\nrename it\n")
        val projectCommands = File(project.basePath!!, ".claude/commands").apply { mkdirs() }
        File(projectCommands, "mr.md").writeText("Write the MR description\n")
        val configurable = CommandsConfigurable(project, user)
        try {
            val table = UIUtil.findComponentOfType(configurable.createComponent(), TableView::class.java)!!
            val rows = (0 until table.rowCount).map { row -> (0..2).map { table.getValueAt(row, it) } }
            assertEquals(
                listOf(listOf("/mr", "This project", "Write the MR description"), listOf("/prefix", "All projects", "use _get prefix")),
                rows,
            )
            assertFalse(configurable.isModified)
        } finally {
            configurable.disposeUIResources()
            FileUtil.delete(File(project.basePath!!, ".claude"))
            FileUtil.delete(user)
        }
    }

    fun `test export and import are offered for every agent, Codex too`() {
        AgentChatSettings.options.agent = "codex"
        val configurable = CommandsConfigurable(project, FileUtil.createTempDirectory("user-commands", null), CommandShare(emptyMap()))
        try {
            configurable.createComponent()
            listOf(configurable.exportAction, configurable.importAction).forEach { action ->
                val event = TestActionEvent.createTestEvent(action)
                action.update(event)
                assertTrue(action.templatePresentation.text, event.presentation.isEnabled)
            }
            assertEquals("Export to Folder…", configurable.exportAction.templatePresentation.text)
            assertEquals("Import from Folder…", configurable.importAction.templatePresentation.text)
        } finally {
            configurable.disposeUIResources()
        }
    }

    /** Lists the user's real ~/.cursor/commands too, so only the project's are checked. */
    fun `test the commands page shows Cursor's commands when Cursor is picked`() {
        AgentChatSettings.options.agent = "cursor"
        File(project.basePath!!, ".claude/commands").apply { mkdirs() }.resolve("claude-only.md").writeText("Claude's\n")
        File(project.basePath!!, ".cursor/commands").apply { mkdirs() }.resolve("cursor-only.md").writeText("Cursor's\n")
        val configurable = CommandsConfigurable(project, FileUtil.createTempDirectory("user-commands", null))
        try {
            val table = UIUtil.findComponentOfType(configurable.createComponent(), TableView::class.java)!!
            val names = (0 until table.rowCount).map { table.getValueAt(it, 0) }
            assertTrue(names.toString(), "/cursor-only" in names)
            assertFalse(names.toString(), "/claude-only" in names)
        } finally {
            configurable.disposeUIResources()
            FileUtil.delete(File(project.basePath!!, ".claude"))
            FileUtil.delete(File(project.basePath!!, ".cursor"))
        }
    }

    fun `test the rules page lists CLAUDE md and memory`() {
        AgentChatSettings.options.agent = "claude"
        val config = FileUtil.createTempDirectory("claude-config", null)
        File(project.basePath!!).mkdirs()
        File(project.basePath, "CLAUDE.md").writeText("# Project\n- MR description format\n")
        val configurable = RulesAndMemoryConfigurable(project, config)
        try {
            val table = UIUtil.findComponentOfType(configurable.createComponent(), TableView::class.java)!!
            val rows = (0 until table.rowCount).map { row -> (0..2).map { table.getValueAt(row, it).toString() } }
            assertTrue(rows.toString(), listOf("Rules · this project", "CLAUDE.md", "Project · 2 lines") in rows)
            assertTrue(rows.toString(), rows.any { it[0] == "Rules · all projects" && it[2] == "Not created yet" })
            assertTrue(rows.toString(), rows.any { it[0] == "Memory index" })
        } finally {
            configurable.disposeUIResources()
            File(project.basePath, "CLAUDE.md").delete()
            FileUtil.delete(config)
        }
    }

    fun `test Cursor's rules are AGENTS md and the rules folder, not CLAUDE md`() {
        val dir = FileUtil.createTempDirectory("cursor-project", null)
        File(dir, "CLAUDE.md").writeText("Claude's\n")
        File(dir, ".cursor/rules").mkdirs()
        File(dir, ".cursor/rules/style.mdc").writeText("---\ndescription: Kotlin style\n---\nUse val.\n")
        try {
            val rules = RuleLayout.CURSOR.list(dir.path)
            assertEquals(listOf("AGENTS.md", "style.mdc"), rules.map { it.file.name })
            assertFalse("AGENTS.md isn't there yet", rules.first().exists)
            assertEquals("Kotlin style · 4 lines", rules.last().about)
            assertEquals(listOf(File(dir, "AGENTS.md")), RuleLayout.CURSOR.targets(dir.path).map { it.second })
        } finally {
            FileUtil.delete(dir)
        }
    }

    fun `test Antigravity's rules come from the project and the folders above it, up to the repository`() {
        val repo = FileUtil.createTempDirectory("repo", null)
        File(repo, ".git").mkdirs()
        File(repo, "AGENTS.md").writeText("Repository rules\n")
        val module = File(repo, "app").apply { mkdirs() }
        File(module, "GEMINI.md").writeText("App rules\n")
        try {
            val rules = RuleLayout.ANTIGRAVITY.list(module.path)
            val files = rules.map { it.file.canonicalFile }
            assertTrue(files.toString(), File(module, "GEMINI.md").canonicalFile in files)
            assertTrue(files.toString(), File(repo, "AGENTS.md").canonicalFile in files)
            assertEquals("Add Rule writes to the project's GEMINI.md", File(module, "GEMINI.md"), RuleLayout.ANTIGRAVITY.targets(module.path).first().second)
        } finally {
            FileUtil.delete(repo)
        }
    }

    fun `test the command dialog checks the name and keeps other frontmatter`() {
        val existing = CustomCommand("mr", CommandScope.USER, "MR", "", "Write it", otherFrontmatter = listOf("model: sonnet"))
        val dialog = CommandDialog(project, existing, setOf("mr" to CommandScope.USER, "fix" to CommandScope.USER))
        try {
            assertNull("its own name is fine", dialog.doValidate())
            dialog.nameField.text = "fix"
            assertNotNull("taken", dialog.doValidate())
            dialog.nameField.text = "two words"
            assertNotNull(dialog.doValidate())
            dialog.nameField.text = "/mr-2"
            dialog.promptArea.text = "Write it well"
            assertNull(dialog.doValidate())
            dialog.doOKAction()
            assertEquals(existing.copy(name = "mr-2", body = "Write it well"), dialog.result)
        } finally {
            if (!dialog.isDisposed) dialog.close(0)
        }
    }
}

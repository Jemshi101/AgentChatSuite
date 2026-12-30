package `in`.bleuphoenix.agentchat.settings

import `in`.bleuphoenix.agentchat.cli.CursorCommands
import `in`.bleuphoenix.agentchat.cli.CustomCommands
import `in`.bleuphoenix.agentchat.settings.CommandShare.Direction
import `in`.bleuphoenix.agentchat.settings.CommandShare.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** Export and import between two "machines" and a shared folder, all in temporary folders. */
class CommandShareTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun machine(name: String, withCodex: Boolean = true, withAntigravity: Boolean = true): Map<SharedAgent, File?> {
        val root = temp.newFolder(name)
        return mapOf(
            SharedAgent.CURSOR to File(root, "cursor/commands"),
            SharedAgent.CLAUDE to File(root, "claude/commands"),
            SharedAgent.CODEX to if (withCodex) File(root, "codex/prompts") else null,
            SharedAgent.ANTIGRAVITY to if (withAntigravity) File(root, "antigravity/global_workflows") else null,
        )
    }

    private fun File.write(path: String, text: String) = File(this, path).apply { parentFile.mkdirs(); writeText(text) }

    private fun CommandShare.all(folder: File, direction: Direction) = copy(scan(folder, direction).entries.filter { it.status != Status.UNCHANGED }, direction)

    @Test
    fun `export then import on another machine gives the same files, frontmatter and subfolders kept`() {
        val mac = machine("mac")
        val windows = machine("windows")
        val shared = temp.newFolder("share")
        val mr = "---\ndescription: \"Draft the MR\"\nallowed-tools: Bash\n---\n\nWrite it.\n"
        mac[SharedAgent.CLAUDE]!!.write("team/mr.md", mr)
        mac[SharedAgent.CURSOR]!!.write("prefix.md", "# prefix\nUse _get\n")
        mac[SharedAgent.CODEX]!!.write("review.md", "Review it\n")
        mac[SharedAgent.ANTIGRAVITY]!!.write("ship.md", "Ship it\n")

        val exported = CommandShare(mac).all(shared, Direction.EXPORT)
        assertEquals(4, exported.written.size)
        assertEquals(mr, File(shared, "claude/team/mr.md").readText())
        assertEquals("Ship it\n", File(shared, "antigravity/ship.md").readText())

        val imported = CommandShare(windows).all(shared, Direction.IMPORT)
        assertEquals(listOf("prefix", "team:mr", "review", "ship"), imported.written.map { it.name })
        assertEquals(mr, File(windows[SharedAgent.CLAUDE], "team/mr.md").readText())
        assertEquals("# prefix\nUse _get\n", File(windows[SharedAgent.CURSOR], "prefix.md").readText())
        assertTrue(CommandShare(windows).scan(shared, Direction.IMPORT).entries.all { it.status == Status.UNCHANGED })
    }

    @Test
    fun `new, changed and unchanged, which side is newer, and line endings don't count`() {
        val local = machine("local")
        val shared = temp.newFolder("share")
        val claude = local[SharedAgent.CLAUDE]!!
        shared.write("claude/same.md", "one\r\ntwo\r\n")
        claude.write("same.md", "one\ntwo\n")
        shared.write("claude/edited.md", "new text\n").setLastModified(2_000_000_000_000)
        claude.write("edited.md", "old text\n").setLastModified(1_000_000_000_000)
        shared.write("claude/added.md", "added\n")

        val entries = CommandShare(local).scan(shared, Direction.IMPORT).entries.associateBy { it.name }
        assertEquals(Status.UNCHANGED, entries.getValue("same").status)
        assertEquals(Status.NEW, entries.getValue("added").status)
        val edited = entries.getValue("edited")
        assertEquals(Status.CHANGED, edited.status)
        assertTrue("the folder's is newer", edited.sourceNewer)
        assertEquals("old text\n", edited.targetText)
        assertEquals("new text\n", edited.sourceText)
    }

    @Test
    fun `only ticked files are written, and nothing is deleted on either side`() {
        val local = machine("local")
        val shared = temp.newFolder("share")
        val claude = local[SharedAgent.CLAUDE]!!
        shared.write("claude/a.md", "a from share\n")
        shared.write("claude/b.md", "b from share\n")
        claude.write("b.md", "b kept\n")
        claude.write("only-here.md", "mine\n")
        shared.write("README.md", "How to use this share\n")

        val share = CommandShare(local)
        val entries = share.scan(shared, Direction.IMPORT).entries
        assertEquals("README isn't a command", listOf("a", "b"), entries.map { it.name })
        share.copy(entries.filter { it.name == "a" }, Direction.IMPORT)

        assertEquals("a from share\n", File(claude, "a.md").readText())
        assertEquals("unticked", "b kept\n", File(claude, "b.md").readText())
        assertEquals("mine\n", File(claude, "only-here.md").readText())
        assertEquals("b from share\n", File(shared, "claude/b.md").readText())
        assertEquals("How to use this share\n", File(shared, "README.md").readText())
        assertEquals("no temporary files left", setOf("a.md", "b.md", "only-here.md"), claude.list()!!.toSet())
    }

    @Test
    fun `hidden, dot-underscore, other, badly named and linked files are skipped`() {
        val local = machine("local")
        val shared = temp.newFolder("share")
        shared.write("claude/good.md", "ok\n")
        shared.write("claude/.hidden.md", "no\n")
        shared.write("claude/._good.md", "mac metadata\n")
        shared.write("claude/.git/x.md", "no\n")
        shared.write("claude/notes.txt", "no\n")
        shared.write("claude/bad name.md", "no\n")
        shared.write("claude/-dash.md", "no\n")
        val outside = temp.newFolder("outside").write("secret.md", "no\n")
        val linked = runCatching {
            Files.createSymbolicLink(File(shared, "claude/link.md").toPath(), outside.toPath())
            Files.createSymbolicLink(File(shared, "claude/linked-dir").toPath(), outside.parentFile.toPath())
        }.isSuccess

        val names = CommandShare(local).scan(shared, Direction.IMPORT).entries.map { it.name }
        assertEquals(listOf("good"), names)
        if (!linked) println("Links not supported here; only the other files were checked")
    }

    @Test
    fun `agents that aren't on this machine are skipped, and a folder without agents is refused`() {
        val local = machine("local", withCodex = false, withAntigravity = false)
        val shared = temp.newFolder("share")
        shared.write("codex/review.md", "x\n")
        shared.write("antigravity/ship.md", "x\n")
        shared.write("cursor/a.md", "x\n")

        val scan = CommandShare(local).scan(shared, Direction.IMPORT)
        assertEquals(listOf(SharedAgent.CURSOR), scan.entries.map { it.agent })

        val empty = temp.newFolder("not-a-share")
        empty.write("README.md", "x\n")
        val refused = CommandShare(local).scan(empty, Direction.IMPORT)
        assertTrue(refused.noAgentFolders)
        assertTrue(refused.entries.isEmpty())
        assertEquals("nothing written", listOf("README.md"), empty.list()!!.toList())
    }

    @Test
    fun `one file that can't be written doesn't stop the rest`() {
        val local = machine("local")
        val shared = temp.newFolder("share")
        shared.write("claude/a.md", "a\n")
        shared.write("claude/blocked/b.md", "b\n")
        shared.write("claude/c.md", "c\n")
        // A file where the folder for blocked/b.md should go.
        local[SharedAgent.CLAUDE]!!.write("blocked", "a file, not a folder\n")

        val result = CommandShare(local).all(shared, Direction.IMPORT)
        assertEquals(listOf("a", "c"), result.written.map { it.name })
        assertEquals(listOf("blocked:b"), result.failed.map { it.entry.name })
        assertEquals("c\n", File(local[SharedAgent.CLAUDE], "c.md").readText())
        val summary = CommandsConfigurable.summary(result, Direction.IMPORT)
        assertTrue(summary, summary.startsWith("Imported 2 commands, 1 failed: /blocked:b (Claude Code): "))
    }

    @Test
    fun `an imported Claude copy isn't overwritten by the next Cursor sync`() {
        val local = machine("local")
        val shared = temp.newFolder("share")
        // Different on purpose: the Claude copy was edited after Cursor's was copied.
        shared.write("cursor/simplify.md", "# simplify\nCursor's version\n")
        shared.write("claude/simplify-flow.md", "Claude's edited version\n")
        shared.write("antigravity/simplify.md", "Antigravity's version\n")

        val result = CommandShare(local).all(shared, Direction.IMPORT)
        assertEquals(3, result.written.size)
        val claude = CursorCommands.Target(local[SharedAgent.CLAUDE]!!, rename = CursorCommands::claudeName)
        val antigravity = CursorCommands.Target(local[SharedAgent.ANTIGRAVITY]!!, arguments = false)
        assertEquals(emptyList<File>(), CursorCommands.sync(local[SharedAgent.CURSOR]!!, claude))
        assertEquals(emptyList<File>(), CursorCommands.sync(local[SharedAgent.CURSOR]!!, antigravity))
        assertEquals("Claude's edited version\n", File(local[SharedAgent.CLAUDE], "simplify-flow.md").readText())
        assertEquals("Antigravity's version\n", File(local[SharedAgent.ANTIGRAVITY], "simplify.md").readText())
    }

    @Test
    fun `a Claude copy kept on import isn't overwritten by the next Cursor sync either`() {
        val local = machine("local")
        val shared = temp.newFolder("share")
        local[SharedAgent.CLAUDE]!!.write("simplify-flow.md", "kept\n").setLastModified(1_000_000_000_000)
        shared.write("cursor/simplify.md", "# simplify\nnew Cursor version\n")
        shared.write("claude/simplify-flow.md", "the folder's\n")

        val share = CommandShare(local)
        share.copy(share.scan(shared, Direction.IMPORT).entries.filter { it.agent == SharedAgent.CURSOR }, Direction.IMPORT)

        val claude = CursorCommands.Target(local[SharedAgent.CLAUDE]!!, rename = CursorCommands::claudeName)
        assertEquals(emptyList<File>(), CursorCommands.sync(local[SharedAgent.CURSOR]!!, claude))
        assertEquals("kept\n", File(local[SharedAgent.CLAUDE], "simplify-flow.md").readText())
    }

    @Test
    fun `without the fix a sync would have overwritten it`() {
        // The case the timestamps guard against: a Cursor file newer than its Claude copy is copied over it.
        val cursor = temp.newFolder("cursor")
        val claude = temp.newFolder("claude")
        File(claude, "simplify-flow.md").apply { writeText("kept\n"); setLastModified(1_000_000_000_000) }
        cursor.write("simplify.md", "# simplify\nnewer\n")
        assertEquals(1, CursorCommands.sync(cursor, CursorCommands.Target(claude, rename = CursorCommands::claudeName)).size)
    }

    @Test
    fun `Claude's folder follows CLAUDE_CONFIG_DIR`() {
        val config = temp.newFolder("config")
        assertEquals(File(config, "commands"), CustomCommands.userDir(env = { if (it == "CLAUDE_CONFIG_DIR") config.path else null }, home = "/home/me"))
        assertEquals(File("/home/me", ".claude/commands"), CustomCommands.userDir(env = { null }, home = "/home/me"))
        assertEquals(File("/home/me", ".claude/commands"), CustomCommands.userDir(env = { " " }, home = "/home/me"))
    }

    @Test
    fun `an exported folder for an agent that has no commands here is left alone`() {
        val local = machine("local")
        val shared = temp.newFolder("share")
        local[SharedAgent.CLAUDE]!!.write("a.md", "a\n")
        CommandShare(local).all(shared, Direction.EXPORT)
        assertEquals(listOf("claude"), shared.list()!!.toList())
        assumeTrue(File(shared, "claude/a.md").isFile)
        assertFalse(File(shared, "cursor").exists())
    }
}

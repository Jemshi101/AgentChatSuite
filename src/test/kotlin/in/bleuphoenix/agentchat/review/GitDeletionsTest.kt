package `in`.bleuphoenix.agentchat.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Committed files deleted in a real git repository, and their text from git. */
class GitDeletionsTest {

    @get:Rule
    val dirs = TemporaryFolder()

    @Test
    fun `deleted committed files and their text before`() {
        val repo = dirs.newFolder("repo").canonicalFile
        File(repo, "lib").mkdirs()
        File(repo, "lib/a.dart").writeText("a\n")
        File(repo, "lib/b.dart").writeText("b\n")
        File(repo, "README.md").writeText("r\n")
        git(repo, "init", "-q")
        git(repo, "add", ".")
        git(repo, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "init")

        assertEquals(emptySet<String>(), GitDeletions.deleted(repo))
        File(repo, "lib/a.dart").delete()
        git(repo, "rm", "-q", "README.md")

        // Asked from a folder inside the repository, as a chat's project can be.
        val project = File(repo, "lib")
        assertEquals(setOf(File(repo, "lib/a.dart").path, File(repo, "README.md").path), GitDeletions.deleted(project))
        assertEquals("a\n", GitDeletions.original(project, File(repo, "lib/a.dart").path))
        assertEquals("git rm took it out of the index: from HEAD", "r\n", GitDeletions.original(project, File(repo, "README.md").path))
        assertNull(GitDeletions.original(project, File(repo, "lib/never.dart").path))
    }

    @Test
    fun `outside a git repository there's nothing`() {
        assertNull(GitDeletions.deleted(dirs.newFolder("plain")))
    }

    private fun git(dir: File, vararg args: String) {
        val process = ProcessBuilder(listOf("git") + args).directory(dir).redirectErrorStream(true).start()
        process.inputStream.readBytes()
        assertEquals(0, process.waitFor())
    }
}

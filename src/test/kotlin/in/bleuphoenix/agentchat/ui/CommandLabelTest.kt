package `in`.bleuphoenix.agentchat.ui

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandLabelTest {
    @Test
    fun `the agent's own description wins`() {
        val input = JsonObject().apply {
            addProperty("command", "git branch -vv | grep '^\\*'")
            addProperty("description", "Show the current branch's upstream")
        }
        assertEquals("Show the current branch's upstream", CommandLabel.of(input, "git branch -vv"))
    }

    @Test
    fun `without one, the programs the command runs`() {
        assertEquals(
            "git branch · grep · git config · git ls-remote",
            CommandLabel.of(null, "git branch -vv | grep '^\\*'; git config --get push.default; git ls-remote --heads origin"),
        )
        assertEquals("git branch · git push", CommandLabel.programs("git branch --unset-upstream && git push -u origin bug/HAP-4737_main"))
    }

    @Test
    fun `separators in quotes and redirects don't split`() {
        assertEquals("echo", CommandLabel.programs("echo 'a; b | c && d'"))
        assertEquals("gradlew test · tail", CommandLabel.programs("./gradlew test 2>&1 | tail -50"))
        assertEquals("flutter test", CommandLabel.programs("CI=true flutter test &> /tmp/out.txt"))
    }

    @Test
    fun `PowerShell and long chains`() {
        assertEquals("Set-Location · git status · flutter", CommandLabel.programs("Set-Location \"C:\\a b\"; git status --short; flutter --version"))
        assertEquals("cd · ls · cat · grep · +2 more", CommandLabel.programs("cd x && ls && cat a && grep b c && wc -l d && head e"))
    }

    @Test
    fun `a blank description falls back`() {
        val input = JsonObject().apply { addProperty("description", "  ") }
        assertEquals("npm run build", CommandLabel.of(input, "npm run build"))
    }
}

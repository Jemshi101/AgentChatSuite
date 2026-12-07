package `in`.bleuphoenix.agentchat.ui

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The plugin's own "Always allow" rules, for agents that offer none (Antigravity). */
class AllowRulesTest {

    private fun command(text: String) = JsonObject().apply { addProperty("command", text) }

    @Test
    fun `a command is allowed by its first word, or first two for tools like git`() {
        assertEquals("Bash(git status)", AllowRules.ruleFor("Bash", command("git status --short")))
        assertEquals("Bash(./gradlew test)", AllowRules.ruleFor("Bash", command("./gradlew test --tests X")))
        assertEquals("Bash(make)", AllowRules.ruleFor("Bash", command("make deploy")))
        assertEquals("Bash(git)", AllowRules.ruleFor("Bash", command("git --version")))
        assertEquals("Read", AllowRules.ruleFor("Read", JsonObject()))
    }

    @Test
    fun `no rule for compound commands or edits`() {
        assertNull(AllowRules.ruleFor("Bash", command("git status && rm -rf build")))
        assertNull(AllowRules.ruleFor("Bash", command("cat a | sh")))
        assertNull(AllowRules.ruleFor("Bash", command("echo \$(whoami)")))
        assertNull(AllowRules.ruleFor("Edit", JsonObject()))
    }

    @Test
    fun `a rule matches that command with any arguments, but not more commands`() {
        assertTrue(AllowRules.matches("Bash(git status)", "Bash", command("git status")))
        assertTrue(AllowRules.matches("Bash(git status)", "Bash", command("git status --short")))
        assertFalse(AllowRules.matches("Bash(git status)", "Bash", command("git statusx")))
        assertFalse(AllowRules.matches("Bash(git status)", "Bash", command("git status; rm -rf ~")))
        assertFalse(AllowRules.matches("Bash(git status)", "Bash", command("git push")))
        assertTrue(AllowRules.matches("Read", "Grep", JsonObject()))
        assertFalse(AllowRules.matches("Read", "Bash", command("cat a")))
    }

    @Test
    fun `the option says what it allows and carries the rule`() {
        val option = AllowRules.optionFor("Bash", command("git log --oneline"))!!
        assertEquals("Always allow git log", option.label)
        assertEquals("Bash(git log)", option.suggestion.get(AllowRules.RULE_KEY).asString)
        assertEquals("Always allow reading", AllowRules.optionFor("Read", JsonObject())!!.label)
    }
}

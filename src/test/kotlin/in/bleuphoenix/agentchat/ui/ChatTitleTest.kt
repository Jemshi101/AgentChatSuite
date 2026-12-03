package `in`.bleuphoenix.agentchat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chat names asked of an agent: what's kept of its reply, and which agent titles are only the first message. */
class ChatTitleTest {

    @Test
    fun `the name is the reply's first line, without quotes, markdown or a closing period`() {
        assertEquals("Login crash fix", ChatTitle.clean("\"Login crash fix.\""))
        assertEquals("Login crash fix", ChatTitle.clean("\n**Login crash fix**\nBecause the app…"))
        assertEquals("Login crash fix", ChatTitle.clean("Title: Login crash fix"))
        assertEquals("Login crash fix", ChatTitle.clean("# Login   crash fix"))
        assertNull(ChatTitle.clean("  \n \"\" "))
    }

    @Test
    fun `a long name is cut with an ellipsis`() {
        val name = ChatTitle.clean("word ".repeat(30))!!
        assertTrue(name, name.length <= 60 && name.endsWith("…"))
    }

    @Test
    fun `an agent title that's only the first message isn't a name`() {
        val message = "What does Greeting.kt do? Answer in two sentences."
        assertTrue(ChatTitle.isJustTheMessage("What does Greeting.kt do? Answer in two sentences.", message))
        assertTrue("Codex and Copilot shorten it", ChatTitle.isJustTheMessage("What does Greeting.kt do?…", message))
        assertFalse(ChatTitle.isJustTheMessage("Greeting.kt File Explanation", message))
        assertFalse(ChatTitle.isJustTheMessage("Explain Greeting.kt", message))
    }

    @Test
    fun `the prompt carries the first message and the start of the reply`() {
        val prompt = ChatTitle.prompt("The app crashes on login", "The crash comes from a null session.")
        assertTrue("The app crashes on login" in prompt)
        assertTrue("The crash comes from a null session." in prompt)
    }
}

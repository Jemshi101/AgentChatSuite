package `in`.bleuphoenix.agentchat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SideQuestionsTest {
    @Test
    fun `only a message starting with btw is a side question`() {
        assertEquals("what's a policy tool?", SideQuestions.question("/btw what's a policy tool?"))
        assertEquals("multi\nline", SideQuestions.question("  /BTW   multi\nline "))
        assertEquals("", SideQuestions.question("/btw"))
        assertNull(SideQuestions.question("/btwx hi"))
        assertNull(SideQuestions.question("fix it /btw"))
        assertNull(SideQuestions.question("/compact"))
    }

    @Test
    fun `the prompt has the conversation and the question`() {
        val items = listOf(
            UserItem("1", "Add a login screen"),
            AssistantTextItem("2", "I'll add it."),
            ToolItem("3", "Bash", "flutter test", "{}", null, null, false, label = "flutter test").apply { status = ToolStatus.Failed },
        )
        val prompt = SideQuestions.prompt(items, "why did the test fail?")
        assertTrue(prompt, "User: Add a login screen\n\nAgent: I'll add it.\n\n[Bash: flutter test (failed)]" in prompt)
        assertTrue(prompt.endsWith("Side question: why did the test fail?"))
    }

    @Test
    fun `a long conversation keeps its latest part`() {
        val items = (1..100).map { UserItem("$it", "message $it " + "x".repeat(1000)) }
        val transcript = SideQuestions.transcript(items)
        assertTrue(transcript.startsWith("(earlier messages left out)"))
        assertTrue("message 100 " in transcript)
        assertTrue("message 1 " !in transcript)
        assertTrue(transcript.length < 62_000)
    }
}

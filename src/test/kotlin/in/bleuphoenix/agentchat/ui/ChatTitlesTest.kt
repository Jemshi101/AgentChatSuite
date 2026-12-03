package `in`.bleuphoenix.agentchat.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import `in`.bleuphoenix.agentchat.agent.SessionInfo

/** Names given to chats whose history the agent keeps: kept by agent and session, and shown in the history. */
class ChatTitlesTest : BasePlatformTestCase() {

    fun `test a renamed chat shows its new name, only for that agent and session`() {
        val titles = ChatTitles.getInstance(project)
        val cursor = SessionInfo("s1", null, "Fix the login bug", 1L, agent = "cursor")
        val copilot = SessionInfo("s1", null, "Add caching", 2L, agent = "copilot")
        val other = SessionInfo("s2", null, "Write tests", 3L, agent = "cursor")

        titles.rename("cursor", "s1", "Login fix")

        assertEquals(listOf("Login fix", "Add caching", "Write tests"), titles.applyTo(listOf(cursor, copilot, other)).map { it.title })
        assertEquals("Login fix", titles.title("cursor", "s1"))
        assertNull(titles.title("copilot", "s1"))
    }

    fun `test a second rename replaces the first`() {
        val titles = ChatTitles.getInstance(project)
        titles.rename("codex", "s9", "First")
        titles.rename("codex", "s9", "Second")
        assertEquals("Second", titles.title("codex", "s9"))
    }
}

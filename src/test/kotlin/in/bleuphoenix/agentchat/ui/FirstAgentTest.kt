package `in`.bleuphoenix.agentchat.ui

import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import `in`.bleuphoenix.agentchat.backends.AgentBackends
import `in`.bleuphoenix.agentchat.settings.AgentChatSettings

/** A first chat, before any agent is chosen, uses whichever agent is installed rather than Claude Code regardless. */
class FirstAgentTest : BasePlatformTestCase() {

    private val options get() = AgentChatSettings.options
    private var savedAgent: String? = null
    private var savedCliPath: String? = null

    override fun setUp() {
        super.setUp()
        savedAgent = options.agent
        savedCliPath = options.cliPath
    }

    override fun tearDown() {
        try {
            options.agent = savedAgent
            options.cliPath = savedCliPath
        } finally {
            super.tearDown()
        }
    }

    fun `test with no agent chosen and Claude Code missing, a new chat uses the first installed agent`() {
        options.agent = null
        options.cliPath = "/nonexistent/claude"
        val expected = AgentBackends.firstInstalled()
        val panel = ChatPanel(project)
        Disposer.register(testRootDisposable, panel)
        waitFor { panel.state.notInstalled.isNotEmpty() }
        if (expected != null) {
            waitFor { panel.state.agent == expected.id }
            assertNull("installed: no install card", panel.state.installHint)
            assertNull("an automatic pick isn't a choice", options.agent)
        } else {
            assertEquals("claude", panel.state.agent)
            assertNotNull("nothing installed: the install card shows", panel.state.installHint)
        }
    }

    fun `test a path set in Settings is the one an agent uses`() {
        val saved = options.agentPaths
        try {
            options.agentPaths = mutableMapOf("copilot" to "/nonexistent/copilot")
            val copilot = AgentBackends.byId("copilot")
            assertNull(copilot.executable())
            assertFalse(copilot.isInstalled())
        } finally {
            options.agentPaths = saved
        }
    }

    fun `test a chosen agent is kept even when it isn't installed`() {
        options.agent = "claude"
        options.cliPath = "/nonexistent/claude"
        val panel = ChatPanel(project)
        Disposer.register(testRootDisposable, panel)
        waitFor { panel.state.notInstalled.isNotEmpty() }
        assertEquals("claude", panel.state.agent)
        assertNotNull(panel.state.installHint)
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("timed out", System.currentTimeMillis() < deadline)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }
}

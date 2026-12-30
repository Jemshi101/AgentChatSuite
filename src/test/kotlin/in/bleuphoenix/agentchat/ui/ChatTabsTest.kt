package `in`.bleuphoenix.agentchat.ui

import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import `in`.bleuphoenix.agentchat.settings.AgentChatSettings
import java.io.File
import java.nio.file.Files

/** The chat tabs: closing one, the others, the last one, and one that's still working. */
class ChatTabsTest : BasePlatformTestCase() {

    private lateinit var dir: File
    private var savedCliPath: String? = null
    private lateinit var tabs: ChatTabs

    override fun setUp() {
        super.setUp()
        // Chats read the CLI's commands when they open; the fake CLI answers without the real one.
        dir = Files.createTempDirectory("fake-claude").toFile().canonicalFile
        val script = File(dir, "fake_claude.py").apply { writeText(File("src/test/resources/fake-cli/fake_claude.py").readText()) }
        val launcher = File(dir, "claude").apply {
            writeText("#!/bin/sh\nexec /usr/bin/python3 -I '${script.path}' \"$@\"\n")
            setExecutable(true)
        }
        savedCliPath = AgentChatSettings.options.cliPath
        AgentChatSettings.options.cliPath = launcher.path
        File(project.basePath!!).mkdirs()
        tabs = ChatTabs(project)
        Disposer.register(testRootDisposable, tabs)
        tabs.add()
    }

    override fun tearDown() {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
            TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT)
            AgentChatSettings.options.cliPath = savedCliPath
            AgentChatSettings.options.nameChats = true
            dir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun `test new chats get a tab and are selected, closing one selects its neighbour`() {
        val first = tabs.tabs.single()
        tabs.add()
        tabs.add()
        assertEquals(3, tabs.tabs.size)
        val second = tabs.tabs[1]
        tabs.select(second)

        tabs.close(second)
        assertEquals(listOf(first, tabs.tabs[1]), tabs.tabs.toList())
        assertSame("the tab after it", tabs.tabs[1], tabs.selected)
        assertTrue(Disposer.isDisposed(second.panel))

        tabs.closeOthers(first)
        assertEquals(listOf(first), tabs.tabs.toList())
        assertSame(first, tabs.selected)
    }

    fun `test a tab moves left and right, staying selected, and stops at the ends`() {
        val first = tabs.tabs.single()
        val second = tabs.add().let { tabs.tabs[1] }
        val third = tabs.add().let { tabs.tabs[2] }
        tabs.select(second)

        tabs.move(third, -2)
        assertEquals(listOf(third, first, second), tabs.tabs.toList())
        tabs.move(third, -1)
        assertEquals("already first", listOf(third, first, second), tabs.tabs.toList())
        tabs.move(first, 5)
        assertEquals(listOf(third, second, first), tabs.tabs.toList())
        assertSame("moving doesn't change the selected chat", second, tabs.selected)
    }

    fun `test the tab strip takes room above the chat`() {
        assertTrue(tabs.component.getComponent(0).preferredSize.height > 20)
    }

    fun `test closing the last chat starts a new one`() {
        val first = tabs.tabs.single()
        tabs.close(first)
        val now = tabs.tabs.single()
        assertNotSame(first, now)
        assertSame(now, tabs.selected)
    }

    fun `test the tab is named after the chat`() {
        val tab = tabs.tabs.single()
        assertEquals("New chat", tab.title)
        tab.panel.suggest("Fix the login bug\nwith details")
        tab.panel.send()
        assertEquals("Fix the login bug", tab.title)
    }

    fun `test Rename on the tab names the chat, and its first message doesn't rename it`() {
        val tab = tabs.tabs.single()
        TestDialogManager.setTestInputDialog { "  Login fix  " }
        tabs.rename(tab)
        assertEquals("Login fix", tab.title)

        tab.panel.suggest("Fix the login bug")
        tab.panel.send()
        assertEquals("Login fix", tab.title)
    }

    fun `test Rename keeps the name when cancelled or left empty`() {
        val tab = tabs.tabs.single()
        TestDialogManager.setTestInputDialog { null }
        tabs.rename(tab)
        assertEquals("New chat", tab.title)
        TestDialogManager.setTestInputDialog { "   " }
        tabs.rename(tab)
        assertEquals("New chat", tab.title)
    }

    fun `test after the first reply, the chat is named by asking its agent`() {
        File(dir, "reply.txt").writeText("\"Login crash fix.\"\n")
        val tab = tabs.tabs.single()
        tab.panel.suggest("The app crashes when I log in after rotating the phone")
        tab.panel.send()
        assertEquals("the first message names it until then", "The app crashes when I log in after rotating the phone", tab.title)

        waitFor { tab.title == "Login crash fix" }
        val prompt = File(dir, "prompts.txt").readText()
        assertTrue(prompt, "The app crashes when I log in after rotating the phone" in prompt)
        assertTrue("asked with Claude's quickest model", File(dir, "args.jsonl").readLines().any { "\"haiku\"" in it })
    }

    fun `test a chat renamed by the user isn't named for them`() {
        File(dir, "reply.txt").writeText("Login crash fix\n")
        val tab = tabs.tabs.single()
        TestDialogManager.setTestInputDialog { "My name" }
        tabs.rename(tab)
        tab.panel.suggest("The app crashes when I log in")
        tab.panel.send()
        dispatchFor(1_500)
        assertEquals("My name", tab.title)
        assertFalse("not asked", File(dir, "prompts.txt").exists())
    }

    fun `test with Name chats off, the first message stays the name`() {
        AgentChatSettings.options.nameChats = false
        File(dir, "reply.txt").writeText("Login crash fix\n")
        val tab = tabs.tabs.single()
        tab.panel.suggest("The app crashes when I log in")
        tab.panel.send()
        dispatchFor(1_500)
        assertEquals("The app crashes when I log in", tab.title)
        assertFalse("not asked", File(dir, "prompts.txt").exists())
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            assertTrue("timed out", System.currentTimeMillis() < deadline)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    private fun dispatchFor(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    fun `test closing a chat that's still working asks first`() {
        tabs.add()
        val busy = tabs.selected!!
        busy.panel.state.busy = true
        TestDialogManager.setTestDialog { Messages.CANCEL }
        tabs.close(busy)
        assertEquals("Cancel keeps it", 2, tabs.tabs.size)

        TestDialogManager.setTestDialog { Messages.OK }
        tabs.close(busy)
        assertEquals(1, tabs.tabs.size)
    }
}

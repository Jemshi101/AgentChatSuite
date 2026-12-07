package `in`.bleuphoenix.agentchat.settings

import com.intellij.openapi.ui.ComboBox
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import javax.swing.JLabel
import com.intellij.util.ui.UIUtil
import com.intellij.ui.components.JBTextField
import com.intellij.testFramework.PlatformTestUtil
import `in`.bleuphoenix.agentchat.backends.AgentBackends

/** The settings page builds headless, shows each agent's CLI and the shortcuts, and saves a model typed into the model box. */
class AgentChatConfigurableTest : BasePlatformTestCase() {

    fun `test a typed model is saved and Default clears it`() {
        val saved = AgentChatSettings.options.model
        val configurable = AgentChatConfigurable()
        try {
            AgentChatSettings.options.model = null
            val component = configurable.createComponent()!!
            configurable.reset()
            @Suppress("UNCHECKED_CAST")
            val model = UIUtil.findComponentsOfType(component, ComboBox::class.java)
                .first { combo -> (0 until combo.itemCount).any { combo.getItemAt(it) == "default" } } as ComboBox<String>
            assertEquals("default", model.selectedItem)

            model.selectedItem = "claude-opus-4-8"
            assertTrue(configurable.isModified)
            configurable.apply()
            assertEquals("claude-opus-4-8", AgentChatSettings.options.model)

            model.selectedItem = "default"
            configurable.apply()
            assertNull(AgentChatSettings.options.model)

            // Each agent's empty path box shows the CLI that would be used, once it's been looked for.
            val expected = AgentBackends.ALL.map { it.findExecutable() ?: "Not found" }
            fun pathHints() = UIUtil.findComponentsOfType(component, JBTextField::class.java).map { it.emptyText.text }
            val deadline = System.currentTimeMillis() + 10_000
            while (!pathHints().containsAll(expected) && System.currentTimeMillis() < deadline) {
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                Thread.sleep(20)
            }
            assertTrue("${pathHints()} has $expected", pathHints().containsAll(expected))

            val labels = UIUtil.findComponentsOfType(component, JLabel::class.java).mapNotNull { it.text }
            assertTrue(labels.toString(), labels.any { it.contains("Focus Agent Chat") })
        } finally {
            configurable.disposeUIResources()
            AgentChatSettings.options.model = saved
        }
    }
}

package `in`.bleuphoenix.agentchat.ide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The requests the Claude right-click menus send, and the console output they take. */
class AgentMenuActionsTest {

    @Test
    fun `each request names what it's about`() {
        val selection = listOf(AgentTarget("app/Main.kt", lines = 3..9))
        val file = listOf(AgentTarget("app/Main.kt"))
        val files = listOf(AgentTarget("A.kt"), AgentTarget("B.kt"))
        val folder = listOf(AgentTarget("app/src", isDirectory = true))
        val mixed = listOf(AgentTarget("app/src", isDirectory = true), AgentTarget("B.kt"))

        assertTrue(AgentTask.Explain.prompt(selection).startsWith("Explain the selected code:"))
        assertTrue(AgentTask.FindBugs.prompt(file).startsWith("Look for bugs in this file:"))
        assertTrue(AgentTask.Refactor.prompt(files).startsWith("Refactor these files "))
        assertTrue(AgentTask.WriteTests.prompt(folder).startsWith("Write unit tests for the code in this folder,"))
        assertTrue(AgentTask.Explain.prompt(mixed).startsWith("Explain the code in these folders and files:"))
        AgentTask.entries.forEach { task -> assertTrue(task.name, "{subject}" !in task.prompt(file)) }
    }

    @Test
    fun `Explain asks Claude not to change anything`() {
        assertTrue(AgentTask.Explain.prompt(listOf(AgentTarget("A.kt"))).endsWith("Don't change any files."))
    }

    @Test
    fun `without a selection the console sends its last lines`() {
        val output = (1..500).joinToString("\n") { "line $it" } + "\n\n"
        val tail = ConsoleOutput.tail(output)
        assertEquals(ConsoleOutput.MAX_LINES, tail.lines().size)
        assertTrue(tail.startsWith("line 201\n"))
        assertTrue(tail.endsWith("line 500"))
        assertEquals(ConsoleOutput.MAX_CHARS, ConsoleOutput.tail("x".repeat(40_000)).length)
    }
}

package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AgentSession
import `in`.bleuphoenix.agentchat.agent.SignInRequired
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import `in`.bleuphoenix.agentchat.agent.TaskStatus
import java.io.File
import java.nio.file.Files

/**
 * [AcpSession] against a fake ACP agent (`fake-cli/fake_acp_agent.py`) that answers with the shapes recorded from
 * Cursor and Antigravity (docs/PROTOCOL-acp.md) and records what it receives.
 */
class AcpSessionTest : BasePlatformTestCase() {

    private lateinit var dir: File
    private lateinit var session: AcpSession
    private val events = java.util.Collections.synchronizedList(mutableListOf<AgentEvent>())
    private var exits = 0

    /** Cursor's plan request and Antigravity's plan file, so both plan flows can be tried with one fake. */
    /** [forks]: like Codex, asks for cursors and forks at them. */
    private class FakeProfile(private val launcher: String, private val forks: Boolean = false) : AcpProfile("fake", "Fake") {
        override val clientCapabilities = if (forks) CodexProfile.clientCapabilities else null
        override val forksAtMessages = forks
        override fun findExecutable() = launcher
        override val arguments = emptyList<String>()
        override val installHint = "Install it."
        override val signInHint = "Sign in."
        override val signIn = CursorProfile.signIn
        override val mcpStore = CursorProfile.mcpStore
        override val ruleLayout = CursorProfile.ruleLayout
        override val oneShot = CursorProfile.oneShot
        override fun modeFor(mode: PermissionMode) = CursorProfile.modeFor(mode)
        override fun buildMode(autoAcceptEdits: Boolean) = "agent"
        override fun planRequest(method: String, params: JsonObject) = CursorProfile.planRequest(method, params)
        override fun planAnswer(accepted: Boolean) = CursorProfile.planAnswer(accepted)
        override fun isPlanFile(path: String) = AntigravityProfile.isPlanFile(path)
    }

    override fun setUp() {
        super.setUp()
        dir = Files.createTempDirectory("fake-acp").toFile()
        val script = File(dir, "fake_acp_agent.py").apply { writeText(File("src/test/resources/fake-cli/fake_acp_agent.py").readText()) }
        val launcher = File(dir, "fake-agent").apply {
            writeText("#!/bin/sh\nexec /usr/bin/python3 -I '${script.path}' \"$@\"\n")
            setExecutable(true)
        }
        session = AcpSession(FakeProfile(launcher.path), dir.path, object : AgentSession.Listener {
            override fun onEvents(events: List<AgentEvent>) {
                this@AcpSessionTest.events += events
            }

            override fun onExit(exitCode: Int, stderr: String) {
                exits++
            }
        })
        Disposer.register(testRootDisposable, session)
    }

    override fun tearDown() {
        try {
            Disposer.dispose(session)
            dir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun `test a reply streams as text with its to-dos, usage and the turn's end`() {
        session.sendUserMessage("hello", emptyList())
        val end = awaitEvent<AgentEvent.TurnEnded>()

        assertFalse(end.failed)
        assertEquals(200_000L, end.contextWindow)
        assertEquals("$events", "echo: hello", events.filterIsInstance<AgentEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(1, events.filterIsInstance<AgentEvent.TextStarted>().size)
        assertEquals(AgentEvent.TodoAdded("plan-0", "Reply", null), events.filterIsInstance<AgentEvent.TodoAdded>().single())
        assertEquals(TaskStatus.Completed, events.filterIsInstance<AgentEvent.TodoUpdated>().single().status)
        assertEquals(1200L, events.filterIsInstance<AgentEvent.ContextUsed>().single().tokens)
        assertEquals("fake-1", session.sessionId)
        assertEquals(listOf("initialize", "session/new", "session/prompt"), receivedMessages().mapNotNull { it.get("method")?.asString })
    }

    fun `test the chat's mode maps to the agent's when the session starts`() {
        session.setMode(PermissionMode.CHOICES.first { it.id == "ask" })
        session.sendUserMessage("hello", emptyList())
        awaitEvent<AgentEvent.TurnEnded>()

        val setMode = received("session/set_mode").single()
        assertEquals("ask", setMode.getAsJsonObject("params").get("modeId").asString)
    }

    fun `test the agent's models are reported, and a model chosen before the start is applied`() {
        session.setModel("fast[]")
        session.sendUserMessage("hello", emptyList())
        awaitEvent<AgentEvent.TurnEnded>()

        val models = events.filterIsInstance<AgentEvent.ModelsReported>().last()
        assertEquals(listOf("default[]", "fast[]"), models.models.map { it.value })
        assertEquals("the chat's choice, not the agent's default", "fast[]", models.current)
        assertEquals("fast[]", received("session/set_model").single().getAsJsonObject("params").get("modelId").asString)
    }

    fun `test an edit reports the file before it, for review`() {
        val file = File(dir, "Greeting.kt").apply { writeText("val old = 1\n") }
        session.sendUserMessage("EDIT ${file.path}", emptyList())
        awaitEvent<AgentEvent.TurnEnded>()

        val started = events.filterIsInstance<AgentEvent.ToolStarted>().single()
        assertEquals("Edit", started.name)
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertEquals(file.path, finished.filePath)
        assertEquals("val old = 1\n", finished.raw?.get("originalFile")?.asString)
        assertEquals("val new = 1\n", file.readText())
    }

    fun `test an edit reported as snippets (Codex) gets its file's text before it, for review`() {
        val file = File(dir, "Greeting.kt").apply { writeText("package sample\n\nval old = 1\n") }
        session.sendUserMessage("SNIPPET ${file.path}", emptyList())
        awaitEvent<AgentEvent.TurnEnded>()

        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertEquals(file.path, finished.filePath)
        assertEquals("package sample\n\nval old = 1\n", finished.raw?.get("originalFile")?.asString)
        assertEquals("package sample\n\nval new = 1\n", file.readText())
    }

    fun `test a command's output sent in its meta (Codex) is its result`() {
        session.sendUserMessage("SHELL", emptyList())
        awaitEvent<AgentEvent.TurnEnded>()

        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertEquals("Greeting.kt", finished.text)
        assertFalse(finished.isError)
    }

    fun `test a plan the agent asks permission to carry out (Codex) is a plan card, built in the same turn`() {
        session.setMode(PermissionMode.CHOICES.first { it.id == "plan" })
        session.sendUserMessage("PLANASK", emptyList())
        val plan = awaitEvent<AgentEvent.PlanProposed>()
        assertEquals("# Add farewell\n\nAdd farewell(name).", plan.plan)
        assertTrue("not shown as a permission prompt", events.none { it is AgentEvent.PermissionRequested })

        session.answerPermission(plan.requestId, true, plan.input)
        awaitTurns(1)

        assertEquals("implement_plan", answers().single().getAsJsonObject("outcome").get("optionId").asString)
        assertEquals("Built.", events.filterIsInstance<AgentEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(AgentEvent.ModeReported("default"), events.filterIsInstance<AgentEvent.ModeReported>().single())
    }

    fun `test an agent that doesn't fork can't go back to a message, and gets no cursors`() {
        session.sendUserMessage("hello", emptyList())
        awaitTurns(1)
        session.sendUserMessage("again", emptyList())
        awaitTurns(2)

        assertFalse(session.canForkAtMessage)
        assertTrue("no cursors without asking for them", events.none { it is AgentEvent.MessageCursor })
    }

    fun `test editing a message forks the session at its cursor (Codex)`() {
        val launcher = File(dir, "fake-agent").path
        val forking = AcpSession(FakeProfile(launcher, forks = true), dir.path, object : AgentSession.Listener {
            override fun onEvents(events: List<AgentEvent>) {
                this@AcpSessionTest.events += events
            }
            override fun onExit(exitCode: Int, stderr: String) = Unit
        })
        Disposer.register(testRootDisposable, forking)

        forking.sendUserMessage("first", emptyList())
        awaitTurns(1)
        forking.sendUserMessage("second", emptyList())
        awaitTurns(2)
        val cursor = events.filterIsInstance<AgentEvent.MessageCursor>().single().id
        assertEquals("before:turn-2", cursor)
        assertTrue(forking.canForkAt(cursor, first = false))
        assertFalse("a message without a cursor can't be gone back to", forking.canForkAt(null, first = false))
        assertTrue("the first message can: a new session", forking.canForkAt(null, first = true))

        forking.forkAt(cursor)
        forking.sendUserMessage("second, edited", emptyList())
        awaitTurns(3)

        val fork = received("session/fork").single().getAsJsonObject("params")
        assertEquals("fake-1", fork.get("sessionId").asString)
        assertEquals(cursor, fork.get("cursorId").asString)
        assertEquals("the edited message goes to the copy", "fork-1", promptSession(received("session/prompt").last()))
        assertEquals("fork-1", forking.sessionId)
    }

    fun `test allowing a permission request picks allow once`() {
        session.sendUserMessage("ASK", emptyList())
        val request = awaitEvent<AgentEvent.PermissionRequested>()
        assertEquals("Bash", request.toolName)
        assertEquals("echo hi", request.detail)
        assertEquals("Not in allowlist: echo", request.reason)
        assertEquals(listOf("Allow always"), request.alwaysOptions.map { it.label })

        session.answerPermission(request.requestId, true, request.input)
        awaitEvent<AgentEvent.TurnEnded>()

        assertEquals("allow-once", answers().single().getAsJsonObject("outcome").get("optionId").asString)
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertFalse(finished.isError)
        assertEquals("hi\n", finished.text)
    }

    fun `test allow always and deny pick the agent's options`() {
        session.sendUserMessage("ASK", emptyList())
        val first = awaitEvent<AgentEvent.PermissionRequested>()
        val always = first.alwaysOptions.single()
        session.answerPermission(first.requestId, true, first.input, JsonArray().apply { add(always.suggestion) })
        awaitEvent<AgentEvent.TurnEnded>()
        events.clear()

        session.sendUserMessage("ASK", emptyList())
        val second = awaitEvent<AgentEvent.PermissionRequested>()
        session.answerPermission(second.requestId, false, second.input)
        awaitEvent<AgentEvent.TurnEnded>()

        assertEquals(listOf("allow-always", "reject-once"), answers().map { it.getAsJsonObject("outcome").get("optionId").asString })
        assertTrue(events.filterIsInstance<AgentEvent.ToolFinished>().single().isError)
    }

    fun `test an accepted Cursor plan is built in the same turn, with the user's edits`() {
        session.setMode(PermissionMode.CHOICES.first { it.id == "plan" })
        session.sendUserMessage("PLAN", emptyList())
        val plan = awaitEvent<AgentEvent.PlanProposed>()
        assertTrue(plan.plan.startsWith("# Add farewell"))

        val edited = plan.input.deepCopy().apply { addProperty("plan", "# Add farewell\n\nEdited by the user.") }
        session.answerPermission(plan.requestId, true, edited)
        awaitTurns(1)

        assertEquals("accepted", answers().single().getAsJsonObject("outcome").get("outcome").asString)
        assertEquals(listOf("plan", "agent"), received("session/set_mode").map { it.getAsJsonObject("params").get("modeId").asString })
        assertEquals(2, received("session/prompt").size)
        assertTrue(promptText(received("session/prompt").last()).contains("Edited by the user."))
        assertEquals("one turn: the build continues the planning turn", 1, events.filterIsInstance<AgentEvent.TurnEnded>().size)
        assertEquals("the chat leaves Plan mode", AgentEvent.ModeReported("default"), events.filterIsInstance<AgentEvent.ModeReported>().single())
    }

    fun `test a plan written as a file is offered when the turn ends and built in a new turn`() {
        session.sendUserMessage("PLANFILE", emptyList())
        awaitEvent<AgentEvent.TurnEnded>()

        val planIndex = events.indexOfFirst { it is AgentEvent.PlanProposed }
        val plan = events[planIndex] as AgentEvent.PlanProposed
        assertTrue("offered before the turn's end", planIndex < events.indexOfFirst { it is AgentEvent.TurnEnded })
        assertEquals("# Add farewell\n\nAdd farewell(name).", plan.plan)
        assertNull("the plan file isn't a project change", events.filterIsInstance<AgentEvent.ToolFinished>().single().raw)

        session.answerPermission(plan.requestId, true, plan.input)
        awaitTurns(2)
        assertTrue(events.any { it is AgentEvent.TurnStarted })
        assertTrue(promptText(received("session/prompt").last()).contains("Add farewell(name)."))
    }

    fun `test stopping cancels the turn`() {
        session.sendUserMessage("WAIT", emptyList())
        awaitReceived("session/prompt", 1)
        session.interrupt()
        val end = awaitEvent<AgentEvent.TurnEnded>()

        assertTrue(end.failed)
        assertEquals("cancelled", end.subtype)
        assertEquals(1, received("session/cancel").size)
    }

    fun `test after a restart the session is loaded again without replaying it into the chat`() {
        session.sendUserMessage("hello", emptyList())
        awaitTurns(1)
        session.restart()
        events.clear()

        session.sendUserMessage("again", emptyList())
        awaitTurns(1)

        assertEquals("fake-1", received("session/load").single().getAsJsonObject("params").get("sessionId").asString)
        assertEquals("echo: again", events.filterIsInstance<AgentEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(0, exits)
    }

    fun `test opening a past chat shows its replay, without its old edits for review, and continues it`() {
        assertTrue(session.openPast("fake-1"))

        assertEquals("fake-1", received("session/load").single().getAsJsonObject("params").get("sessionId").asString)
        assertEquals(AgentEvent.UserMessage("earlier"), events.filterIsInstance<AgentEvent.UserMessage>().single())
        assertEquals("replayed", events.filterIsInstance<AgentEvent.TextDelta>().joinToString("") { it.text })
        assertNull("an old edit isn't a change to review", events.filterIsInstance<AgentEvent.ToolFinished>().single().raw)

        session.sendUserMessage("next", emptyList())
        awaitTurns(1)
        assertEquals("fake-1", promptSession(received("session/prompt").single()))
    }

    fun `test an agent that isn't signed in asks for sign-in, and works once signed in`() {
        val signedOut = File(dir, "signed-out").apply { writeText("") }
        try {
            session.sendUserMessage("hello", emptyList())
            fail("expected SignInRequired")
        } catch (e: SignInRequired) {
            assertTrue(e.message!!.contains("isn't signed in"))
        }

        signedOut.delete()
        session.restart()
        session.sendUserMessage("hello", emptyList())
        assertFalse(awaitEvent<AgentEvent.TurnEnded>().failed)
    }

    fun `test the history lists only this project's chats`() {
        val launcher = File(dir, "fake-agent").path
        val history = AcpHistory(FakeProfile(launcher)).list(dir.path)

        assertEquals(listOf("fake-1"), history.map { it.id })
        assertEquals("Fix the typo", history.single().title)
        assertEquals("fake", history.single().agent)
        assertNull("not a file the chat can rename or delete", history.single().file)
        assertEquals(java.time.Instant.parse("2026-12-01T11:59:29Z").toEpochMilli(), history.single().updated)
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private fun promptSession(message: JsonObject) = message.getAsJsonObject("params").get("sessionId").asString

    private inline fun <reified T : AgentEvent> awaitEvent(): T {
        waitFor("a ${T::class.simpleName}") { events.any { it is T } }
        return synchronized(events) { events.first { it is T } as T }
    }

    private fun awaitTurns(count: Int) = waitFor("$count turn ends") { events.count { it is AgentEvent.TurnEnded } >= count }

    private fun awaitReceived(method: String, count: Int) = waitFor("$count $method") { received(method).size >= count }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!synchronized(events) { condition() }) {
            if (System.currentTimeMillis() > deadline) fail("Timed out waiting for $what; events: $events")
            Thread.sleep(20)
        }
    }

    private fun receivedMessages(): List<JsonObject> = File(dir, "received.jsonl").takeIf { it.exists() }?.readLines().orEmpty()
        .map { JsonParser.parseString(it).asJsonObject }

    private fun received(method: String) = receivedMessages().filter { it.get("method")?.asString == method }

    /** The client's answers to the agent's requests (the fake's ids start at 0). */
    private fun answers() = receivedMessages().filter { !it.has("method") && it.has("result") }.map { it.getAsJsonObject("result") }

    private fun promptText(message: JsonObject) = message.getAsJsonObject("params").getAsJsonArray("prompt")
        .joinToString("") { it.asJsonObject.get("text")?.asString.orEmpty() }
}

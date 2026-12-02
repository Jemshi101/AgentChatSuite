package `in`.bleuphoenix.agentchat.agent.acp

import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.util.Disposer
import `in`.bleuphoenix.agentchat.edit.InlineEditRunner
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AgentSession
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import java.io.File
import java.nio.file.Files

/**
 * [AcpSession] with the real, signed-in agents, in a one-file Kotlin project. Skipped unless asked for, since it
 * uses the agents' accounts:
 *
 *     ./gradlew test --tests '*AcpLiveTest*' -Pagentchat.liveAcp=cursor,antigravity
 */
class AcpLiveTest : BasePlatformTestCase() {

    private val agents = System.getProperty("agentchat.liveAcp").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
    private val events = mutableListOf<AgentEvent>()

    fun `test one-shot requests get a text reply from each agent`() {
        listOf("cursor" to CursorProfile, "antigravity" to AntigravityProfile, "copilot" to CopilotProfile, "codex" to CodexProfile)
            .filter { it.first in agents }.forEach { (id, profile) ->
            val dir = Files.createTempDirectory("acp-oneshot-$id").toFile()
            try {
                val reply = InlineEditRunner.run(
                    dir.path,
                    "Fix the spelling in this Kotlin line and reply with only the corrected line: println(\"Helo\")",
                    model = null,
                    indicator = EmptyProgressIndicator(),
                    agent = AcpBackend(profile),
                )
                println("[$id] one-shot: $reply")
                assertTrue(reply, reply.contains("println(\"Hello\")"))
                assertEquals("nothing written", 0, dir.listFiles()!!.size)
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    fun `test Cursor answers, and its edit can be reviewed`() = live("cursor", CursorProfile)

    fun `test GitHub Copilot answers, and its edit can be reviewed`() = live("copilot", CopilotProfile)

    fun `test OpenAI Codex answers, and its edit can be reviewed`() = live("codex", CodexProfile)

    /** Edit or Retry on a message: Codex forks the chat at the cursor before it, so it forgets that message. */
    fun `test OpenAI Codex goes back to an earlier message`() {
        if ("codex" !in agents) return
        val dir = Files.createTempDirectory("acp-live-codex-fork").toFile()
        val session = AcpSession(CodexProfile, dir.path, object : AgentSession.Listener {
            override fun onEvents(events: List<AgentEvent>) = synchronized(this@AcpLiveTest.events) { this@AcpLiveTest.events += events }.let { }
            override fun onExit(exitCode: Int, stderr: String) = Unit
        })
        Disposer.register(testRootDisposable, session)
        try {
            session.setEffort("low")
            listOf("apple", "banana", "cherry").forEachIndexed { i, word ->
                session.sendUserMessage("Remember the word $word. Reply with just: ok", emptyList())
                awaitTurn(i + 1)
            }
            val cursor = snapshot().filterIsInstance<AgentEvent.MessageCursor>().last().id
            session.forkAt(cursor)
            session.sendUserMessage("Which words have I asked you to remember? Reply with just the words.", emptyList())
            awaitTurn(4)
            val reply = snapshot().filterIsInstance<AgentEvent.TextDelta>().joinToString("") { it.text }.substringAfterLast("ok")
            println("[codex] after the fork: $reply")
            assertTrue(reply, "apple" in reply.lowercase() && "banana" in reply.lowercase())
            assertFalse("cherry was after the fork point: $reply", "cherry" in reply.lowercase())
        } finally {
            Disposer.dispose(session)
            dir.deleteRecursively()
        }
    }

    /** `-Pagentchat.liveAcp=copilot-signed-out`: before `copilot login`, a chat asks to sign in. */
    fun `test GitHub Copilot asks to sign in when it isn't`() = signedOut("copilot", CopilotProfile, "copilot login")

    /** `-Pagentchat.liveAcp=codex-signed-out`: before `codex login`, a chat asks to sign in. */
    fun `test OpenAI Codex asks to sign in when it isn't`() = signedOut("codex", CodexProfile, "codex login")

    private fun signedOut(id: String, profile: AcpProfile, command: String) {
        if ("$id-signed-out" !in agents) return
        val dir = Files.createTempDirectory("acp-live-$id").toFile()
        val session = AcpSession(profile, dir.path, object : AgentSession.Listener {
            override fun onEvents(events: List<AgentEvent>) = Unit
            override fun onExit(exitCode: Int, stderr: String) = Unit
        })
        Disposer.register(testRootDisposable, session)
        try {
            session.sendUserMessage("hello", emptyList())
            fail("expected SignInRequired")
        } catch (e: `in`.bleuphoenix.agentchat.agent.SignInRequired) {
            println("[$id] ${e.message}")
            assertTrue(e.message!!.contains(command))
        } finally {
            dir.deleteRecursively()
        }
    }

    fun `test Antigravity answers, and its edit can be reviewed`() = live("antigravity", AntigravityProfile)

    private fun live(id: String, profile: AcpProfile) {
        if (id !in agents) return
        val dir = Files.createTempDirectory("acp-live-$id").toFile()
        val file = File(dir, "Greeting.kt").apply {
            writeText("package sample\n\nfun greeting(name: String? = null): String = \"Helo, \${name ?: \"world\"}!\"\n")
        }
        lateinit var session: AcpSession
        session = AcpSession(profile, dir.path, object : AgentSession.Listener {
            override fun onEvents(events: List<AgentEvent>) {
                events.forEach { event ->
                    println("[$id] $event".take(300))
                    // As the user would: allow what the agent asks.
                    if (event is AgentEvent.PermissionRequested) Thread { session.answerPermission(event.requestId, true, event.input) }.start()
                }
                synchronized(this@AcpLiveTest.events) { this@AcpLiveTest.events += events }
            }

            override fun onExit(exitCode: Int, stderr: String) = println("[$id] exited $exitCode: $stderr")
        })
        Disposer.register(testRootDisposable, session)
        try {
            session.setMode(PermissionMode.CHOICES.first { it.id == "manual" })

            session.sendUserMessage("What does Greeting.kt do? Answer in one sentence.", emptyList())
            val first = awaitTurn(1)
            assertFalse("$first", first.failed)
            assertTrue("a reply", snapshot().any { it is AgentEvent.TextDelta })

            session.sendUserMessage("Fix the typo in Greeting.kt. Change nothing else.", emptyList())
            val second = awaitTurn(2)
            assertFalse("$second", second.failed)
            val edit = snapshot().filterIsInstance<AgentEvent.ToolFinished>().lastOrNull { it.raw?.has("originalFile") == true }
            assertNotNull("an edit with the file before it", edit)
            assertTrue(edit!!.raw!!.get("originalFile").asString.contains("Helo,"))
            assertTrue(file.readText().contains("Hello,"))
            // An agent that asks before editing shows the change on the card.
            snapshot().filterIsInstance<AgentEvent.PermissionRequested>().filter { it.toolName == "Edit" }.forEach {
                assertTrue("the edit's permission can be reviewed: ${it.input}", it.reviewable)
            }

            // The chat is in the agent's history for this folder, and reopens with its messages.
            val id = session.sessionId!!
            // Codex saves a session's listing a little after its turn ends.
            val listedBy = System.currentTimeMillis() + 20_000
            while (AcpHistory(profile).list(dir.path).none { it.id == id }) {
                if (System.currentTimeMillis() > listedBy) fail("not listed: $id")
                Thread.sleep(1_000)
            }
            // Codex lets one client use a session at a time: close this chat first, as closing its tab would.
            Disposer.dispose(session)
            val reopened = mutableListOf<AgentEvent>()
            val past = AcpSession(profile, dir.path, object : AgentSession.Listener {
                override fun onEvents(events: List<AgentEvent>) = synchronized(reopened) { reopened += events }.let { }
                override fun onExit(exitCode: Int, stderr: String) = Unit
            })
            Disposer.register(testRootDisposable, past)
            assertTrue(past.openPast(id))
            val replayed = synchronized(reopened) { reopened.toList() }
            println("[$id] replay: ${replayed.filterIsInstance<AgentEvent.UserMessage>()}")
            assertEquals(2, replayed.filterIsInstance<AgentEvent.UserMessage>().size)
            assertTrue("old edits aren't for review", replayed.filterIsInstance<AgentEvent.ToolFinished>().all { it.raw == null })
        } finally {
            Disposer.dispose(session)
            dir.deleteRecursively()
        }
    }

    private fun snapshot(): List<AgentEvent> = synchronized(events) { events.toList() }

    private fun awaitTurn(count: Int): AgentEvent.TurnEnded {
        val deadline = System.currentTimeMillis() + 240_000
        while (snapshot().count { it is AgentEvent.TurnEnded } < count) {
            if (System.currentTimeMillis() > deadline) fail("No turn end after 4 minutes")
            Thread.sleep(200)
        }
        return snapshot().filterIsInstance<AgentEvent.TurnEnded>()[count - 1]
    }
}

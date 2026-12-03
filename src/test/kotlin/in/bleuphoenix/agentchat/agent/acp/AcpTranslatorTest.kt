package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Model lists and tool results in the shapes the agents send (docs/PROTOCOL-acp.md). */
class AcpTranslatorTest {

    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test
    fun `Antigravity's config options give models, each with the thinking levels`() {
        val session = json(
            """{"configOptions": [
                 {"id": "model", "category": "model", "currentValue": "gemini-4-neon",
                  "options": [{"value": "gemini-4-neon", "name": "Gemini 4 Neon"}, {"value": "claude-opus-5-5", "name": "Claude Opus 5.5"}]},
                 {"id": "thought_level", "category": "thought_level", "currentValue": "high",
                  "options": [{"value": "low"}, {"value": "medium"}, {"value": "high"}, {"value": "xhigh"}]}],
                "models": {"currentModelId": "gemini-4-neon-high", "availableModels": [{"modelId": "gemini-4-neon-high", "name": "x"}]}}""",
        )
        val reported = AcpTranslator.models(session, "thought_level")!!

        assertEquals(listOf("gemini-4-neon", "claude-opus-5-5"), reported.models.map { it.value })
        assertEquals("Gemini 4 Neon", reported.models.first().displayName)
        assertEquals(listOf("low", "medium", "high", "xhigh"), reported.models.first().effortLevels)
        assertEquals("gemini-4-neon", reported.current)
        assertEquals("high", reported.effort)
    }

    @Test
    fun `Cursor's models carry their options in the id, with no separate effort`() {
        val session = json(
            """{"models": {"currentModelId": "default[]", "availableModels": [
                 {"modelId": "default[]", "name": "Auto"},
                 {"modelId": "claude-opus-5-5[context=300k,effort=medium,fast=false]", "name": "Opus 5.5"}]}}""",
        )
        val reported = AcpTranslator.models(session, null)!!

        assertEquals(2, reported.models.size)
        assertEquals("default[]", reported.current)
        assertEquals(emptyList<String>(), reported.models.last().effortLevels)
        assertNull(reported.effort)
    }

    @Test
    fun `the agent's name for the chat is reported, but not while replaying a past chat`() {
        val translator = AcpTranslator()
        assertEquals(
            listOf(AgentEvent.TitleReported("Fix Greeting Typo")),
            translator.update(json("""{"sessionUpdate": "session_info_update", "title": "Fix Greeting Typo"}""")),
        )
        assertEquals("Codex's thread status alone", emptyList<AgentEvent>(), translator.update(json("""{"sessionUpdate": "session_info_update", "_meta": {}}""")))
    }

    @Test
    fun `no models, no event`() {
        assertNull(AcpTranslator.models(json("""{"sessionId": "s"}"""), null))
    }

    private fun finished(translator: AcpTranslator, call: String): AgentEvent.ToolFinished {
        translator.update(json("""{"sessionUpdate": "tool_call", "toolCallId": "t", "kind": "edit", "title": "Edit", "status": "pending"}"""))
        return translator.update(json(call)).filterIsInstance<AgentEvent.ToolFinished>().single()
    }

    @Test
    fun `Copilot's edit diff is only the lines around it, put back into the whole file`() {
        val now = "package sample\n\nfun a() = 1\nfun greeting() = \"Hello\"\nfun b() = 2\n"
        val translator = AcpTranslator(readFile = { now })
        val done = finished(
            translator,
            """{"sessionUpdate": "tool_call_update", "toolCallId": "t", "status": "completed", "content": [
                 {"type": "diff", "path": "/p/Greeting.kt", "oldText": "fun greeting() = \"Helo\"\n", "newText": "fun greeting() = \"Hello\"\n"}]}""",
        )
        assertEquals("package sample\n\nfun a() = 1\nfun greeting() = \"Helo\"\nfun b() = 2\n", done.raw!!.get("originalFile").asString)
    }

    @Test
    fun `Cursor's edit diff is the whole file, taken as it is`() {
        val translator = AcpTranslator(readFile = { "new\n" })
        val done = finished(
            translator,
            """{"sessionUpdate": "tool_call_update", "toolCallId": "t", "status": "completed", "content": [
                 {"type": "diff", "path": "/p/A.kt", "oldText": "old\n", "newText": "new\n"}]}""",
        )
        assertEquals("old\n", done.raw!!.get("originalFile").asString)
    }

    private val greeting = "package sample\n\nfun a() = 1\n\nfun greeting() = \"Helo\"\n\nfun b() = 2\n"

    private val greetingPatch = """
        |
        |diff --git a/p/Greeting.kt b/p/Greeting.kt
        |index 0000000..0000000 100644
        |--- a/p/Greeting.kt
        |+++ b/p/Greeting.kt
        |@@ -1,3 +1,3 @@
        |-package sample
        |+package demo
        |
        |@@ -4,4 +4,4 @@
        |
        |-fun greeting() = "Helo"
        |+fun greeting() = "Hello"
        |
        |
    """.trimMargin()

    @Test
    fun `a unified diff's hunks go into the file, found by their lines`() {
        assertEquals(
            "package demo\n\nfun a() = 1\n\nfun greeting() = \"Hello\"\n\nfun b() = 2\n",
            AcpTranslator.applyPatch(greeting, greetingPatch),
        )
        assertNull("a hunk that isn't in the file", AcpTranslator.applyPatch("other\n", greetingPatch))
        assertNull("no hunks", AcpTranslator.applyPatch(greeting, "diff --git a/x b/x\n"))
    }

    @Test
    fun `Copilot's edit permission can be reviewed from its unified diff`() {
        val translator = AcpTranslator(readFile = { greeting })
        val params = JsonObject().apply {
            add("toolCall", JsonObject().apply {
                addProperty("toolCallId", "e")
                addProperty("title", "Update file")
                addProperty("kind", "edit")
                add("rawInput", JsonObject().apply {
                    addProperty("fileName", "/p/Greeting.kt")
                    addProperty("diff", greetingPatch)
                })
            })
            add("options", json("""{"o": [{"optionId": "allow_once", "kind": "allow_once"}]}""").getAsJsonArray("o"))
        }
        val asked = translator.permission("r", params) as AgentEvent.PermissionRequested

        assertTrue(asked.reviewable)
        assertEquals("/p/Greeting.kt", asked.detail)
        assertEquals(greeting, asked.input!!.get("old_string").asString)
        assertTrue(asked.input!!.get("new_string").asString.contains("\"Hello\""))
    }

    @Test
    fun `Copilot's command output loses its shell suffix and gives the exit code`() {
        val translator = AcpTranslator()
        translator.update(json("""{"sessionUpdate": "tool_call", "toolCallId": "s", "kind": "execute", "title": "ls", "status": "pending"}"""))
        val done = translator.update(
            json(
                """{"sessionUpdate": "tool_call_update", "toolCallId": "s", "status": "completed",
                   "content": [{"type": "content", "content": {"type": "text", "text": "nope\n<shellId: 3 completed with exit code 2>"}}],
                   "rawOutput": {"contents": [{"type": "shell_exit", "exitCode": 2}]}}""",
            ),
        ).filterIsInstance<AgentEvent.ToolFinished>().single()
        assertEquals("nope", done.text)
        assertTrue(done.isError)
    }
}

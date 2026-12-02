package `in`.bleuphoenix.agentchat.agent.acp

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

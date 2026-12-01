package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Model lists in the shapes Cursor and Antigravity send with `session/new` (docs/PROTOCOL-acp.md). */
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
}

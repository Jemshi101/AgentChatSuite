package `in`.bleuphoenix.agentchat.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Print-mode replies as each CLI writes them (`-p --output-format json`). */
class OneShotTest {

    @Test
    fun `Cursor's reply has Claude's shape`() {
        val output = """{"type":"result","subtype":"success","is_error":false,"duration_ms":3269,"result":"hello there","session_id":"s"}"""
        assertEquals("hello there", CursorOneShot { "agent" }.reply(output, 0, "", "Failed"))
    }

    @Test
    fun `Antigravity's reply is its response`() {
        val output = """{"conversation_id":"c","status":"SUCCESS","response":"fun main() { println(\"Hello\") }\n","num_turns":1}"""
        assertEquals("fun main() { println(\"Hello\") }", AntigravityOneShot { "agy" }.reply(output, 0, "", "Failed"))
    }

    @Test
    fun `Antigravity's error is reported, after the line it prints first`() {
        val output = "error: Error: empty prompt.\n" +
            """{"conversation_id":"","status":"ERROR","response":"","error":"Error: empty prompt. Usage: agy --print \"your prompt here\""}"""
        val error = assertThrows(IOException::class.java) { AntigravityOneShot { "agy" }.reply(output, 1, "", "The agent couldn't write a commit message") }
        assertTrue(error.message, error.message!!.startsWith("The agent couldn't write a commit message: Error: empty prompt."))
    }

    @Test
    fun `the prompt goes on stdin for Cursor and in the flag for Antigravity`() {
        val cursor = CursorOneShot { "agent" }.commandLine("/tmp", "Fix it", model = null)!!
        assertTrue(cursor.parametersList.list.containsAll(listOf("-p", "--mode", "ask")))
        assertFalse(cursor.parametersList.list.contains("Fix it"))
        val antigravity = AntigravityOneShot { "agy" }.commandLine("/tmp", "Fix it", model = null)!!
        assertTrue(antigravity.parametersList.list.contains("-p=Fix it"))
    }
}

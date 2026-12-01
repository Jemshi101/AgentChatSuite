package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.diagnostic.logger
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * JSON-RPC 2.0 with an ACP agent's process: one message per line on stdio (see docs/PROTOCOL-acp.md). Ids are per
 * direction: the agent's requests may reuse ids this side has used, and may be numbers or strings.
 */
class AcpConnection(commandLine: GeneralCommandLine, private val handler: Handler) {

    interface Handler {
        /** A notification from the agent (`session/update`). Called on the reader thread, in order. */
        fun onNotification(method: String, params: JsonObject)

        /** A request from the agent; answer it with [respond] or [respondError], from any thread. */
        fun onRequest(id: JsonElement, method: String, params: JsonObject)

        /** The process exited. Called on the reader thread. */
        fun onExit(exitCode: Int, stderr: String)
    }

    /** A JSON-RPC error from the agent. */
    class AcpError(val code: Int, message: String, val data: JsonElement?) : IOException(message)

    private val process: Process = commandLine.createProcess()
    private val nextId = AtomicLong()
    private val awaiting = ConcurrentHashMap<Long, (JsonElement?, AcpError?) -> Unit>()
    private val stderr = StringBuilder()

    @Volatile
    private var closed = false

    init {
        val stderrReader = thread(name = "acp-stderr", isDaemon = true) {
            process.errorStream.bufferedReader(StandardCharsets.UTF_8).forEachLine { line ->
                synchronized(stderr) {
                    stderr.appendLine(line)
                    if (stderr.length > MAX_STDERR) stderr.delete(0, stderr.length - MAX_STDERR)
                }
            }
        }
        thread(name = "acp-stdout", isDaemon = true) {
            process.inputStream.bufferedReader(StandardCharsets.UTF_8).forEachLine(::receive)
            val exitCode = process.waitFor()
            stderrReader.join(STDERR_JOIN_MS)
            val error = AcpError(-32000, "The agent exited (code $exitCode).", null)
            awaiting.keys.toList().forEach { id -> awaiting.remove(id)?.invoke(null, error) }
            if (!closed) handler.onExit(exitCode, synchronized(stderr) { stderr.toString() })
        }
    }

    val isAlive: Boolean get() = process.isAlive

    private fun receive(line: String) {
        if (line.isBlank()) return
        val message = runCatching { JsonParser.parseString(line).asJsonObject }.getOrElse {
            LOG.info("Not JSON from the agent: ${line.take(200)}")
            return
        }
        val method = message.get("method")?.takeIf { it.isJsonPrimitive }?.asString
        val id = message.get("id")
        val params = message.get("params")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        try {
            when {
                method != null && id != null && !id.isJsonNull -> handler.onRequest(id, method, params)
                method != null -> handler.onNotification(method, params)
                id != null && id.isJsonPrimitive && id.asJsonPrimitive.isNumber -> {
                    val callback = awaiting.remove(id.asLong) ?: return
                    val error = message.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
                    if (error != null) {
                        callback(null, AcpError(error.get("code")?.asInt ?: -32603, error.get("message")?.asString ?: "Error", error.get("data")))
                    } else {
                        callback(message.get("result") ?: JsonNull.INSTANCE, null)
                    }
                }
            }
        } catch (e: Exception) {
            LOG.warn("Couldn't handle an ACP message: ${line.take(200)}", e)
        }
    }

    /** Sends a request; [onResponse] gets the result or the error, on the reader thread. */
    fun request(method: String, params: JsonObject, onResponse: (JsonElement?, AcpError?) -> Unit) {
        val id = nextId.getAndIncrement()
        awaiting[id] = onResponse
        try {
            send(JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                addProperty("id", id)
                addProperty("method", method)
                add("params", params)
            })
        } catch (e: IOException) {
            awaiting.remove(id)
            onResponse(null, AcpError(-32000, e.message ?: "Couldn't reach the agent.", null))
        }
    }

    /** Sends a request and waits up to [timeoutSeconds] for its result. */
    fun call(method: String, params: JsonObject, timeoutSeconds: Long): JsonElement {
        val done = CountDownLatch(1)
        var result: JsonElement? = null
        var error: AcpError? = null
        request(method, params) { r, e ->
            result = r
            error = e
            done.countDown()
        }
        if (!done.await(timeoutSeconds, TimeUnit.SECONDS)) throw IOException("The agent didn't answer $method in $timeoutSeconds s.")
        error?.let { throw it }
        return result ?: JsonNull.INSTANCE
    }

    fun notify(method: String, params: JsonObject) = send(JsonObject().apply {
        addProperty("jsonrpc", "2.0")
        addProperty("method", method)
        add("params", params)
    })

    fun respond(id: JsonElement, result: JsonElement?) = send(JsonObject().apply {
        addProperty("jsonrpc", "2.0")
        add("id", id)
        add("result", result ?: JsonNull.INSTANCE)
    })

    fun respondError(id: JsonElement, code: Int, message: String) = send(JsonObject().apply {
        addProperty("jsonrpc", "2.0")
        add("id", id)
        add("error", JsonObject().apply {
            addProperty("code", code)
            addProperty("message", message)
        })
    })

    @Synchronized
    private fun send(message: JsonObject) {
        val stdin = process.outputStream
        stdin.write((message.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
        stdin.flush()
    }

    fun close() {
        closed = true
        runCatching { process.outputStream.close() }
        process.destroy()
    }

    companion object {
        private val LOG = logger<AcpConnection>()
        private const val MAX_STDERR = 4000
        private const val STDERR_JOIN_MS = 1000L

        const val METHOD_NOT_FOUND = -32601
        const val INTERNAL_ERROR = -32603
    }
}

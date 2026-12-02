package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.diagnostic.logger
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AgentSession
import `in`.bleuphoenix.agentchat.agent.McpControl
import `in`.bleuphoenix.agentchat.agent.SignInRequired
import `in`.bleuphoenix.agentchat.agent.acp.AcpTranslator.Companion.arr
import `in`.bleuphoenix.agentchat.agent.acp.AcpTranslator.Companion.obj
import `in`.bleuphoenix.agentchat.agent.acp.AcpTranslator.Companion.str
import `in`.bleuphoenix.agentchat.agent.DEFAULT_MODEL
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * One chat with an ACP agent ([profile]): the agent's process starts with the first message and is started again,
 * continuing the same session, if it exits. Calls block on the agent: make them off the EDT.
 */
class AcpSession(
    private val profile: AcpProfile,
    private val workDir: String,
    private val listener: AgentSession.Listener,
) : AgentSession, AcpConnection.Handler {

    @Volatile
    private var connection: AcpConnection? = null

    @Volatile
    override var sessionId: String? = null
        private set

    override val mcp: McpControl? = null

    private val translator = AcpTranslator()

    // The chat's choices, applied when the session starts and whenever they change.
    @Volatile
    private var mode: PermissionMode? = null
    private var agentMode: String? = null
    @Volatile
    private var model: String? = null
    @Volatile
    private var effort: String? = null

    init {
        // The models this agent offered last time, so the picker isn't empty before the first message.
        catalogs[profile.id]?.let { listener.onEvents(listOf(it)) }
    }

    /** An agent request waiting for the user: its JSON-RPC id and options, or a plan the agent wrote as a file. */
    private class Pending(val rpcId: JsonElement?, val options: JsonArray? = null, val plan: Boolean = false)

    private val pending = ConcurrentHashMap<String, Pending>()
    private val requestKeys = AtomicInteger()

    // Prompts: one runs at a time; one sent meanwhile waits for it.
    private val lock = Any()
    private var promptRunning = false
    private var turnStart = 0L
    private val queued = ArrayDeque<JsonArray>()

    // Sent when the running prompt ends, continuing the turn: building a plan the agent was told was accepted.
    private var followUp: Pair<String, String>? = null // mode to switch to, message

    // A plan the agent wrote as a file in this turn, offered when the turn ends.
    @Volatile
    private var planWritten: String? = null

    // session/load replays the conversation; the chat already shows it.
    @Volatile
    private var replaying = false

    @Volatile
    private var disposed = false

    // ---- starting -----------------------------------------------------------------------------------------------

    @Synchronized
    private fun ensureStarted(): AcpConnection {
        check(!disposed) { "Chat is closed" }
        connection?.takeIf { it.isAlive }?.let { return it }

        val executable = profile.executable()
            ?: throw IOException("Could not find the ${profile.displayName} CLI. ${profile.installHint}")
        val commandLine = GeneralCommandLine(listOf(executable) + profile.arguments)
            .withWorkDirectory(workDir)
            .withCharset(StandardCharsets.UTF_8)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
        val started = AcpConnection(commandLine, this)
        connection = started
        try {
            val init = started.call("initialize", initializeParams(profile.clientCapabilities), START_SECONDS).asJsonObject
            val capabilities = init.obj("agentCapabilities") ?: JsonObject()
            val session = startSession(started, capabilities)
            agentMode = session?.obj("modes")?.str("currentModeId")
            session?.let { AcpTranslator.models(it, profile.effortOption) }?.let { models ->
                catalogs[profile.id] = models
                // A model or effort chosen before the start wins over the agent's current one.
                listener.onEvents(listOf(models.copy(current = model ?: models.current, effort = effort ?: models.effort)))
            }
            mode?.let { applyMode(started, it) }
            model?.let { applyModel(started, it) }
            effort?.let { applyEffort(started, it) }
            LOG.info("${profile.displayName} session $sessionId started")
        } catch (e: AcpConnection.AcpError) {
            stop(started)
            throw if (e.message.orEmpty().contains("auth", ignoreCase = true)) {
                SignInRequired("${profile.displayName} isn't signed in. ${profile.signInHint}")
            } else {
                IOException("${profile.displayName}: ${e.message}")
            }
        } catch (e: Exception) {
            stop(started)
            throw e
        }
        return started
    }

    /** A new session, or the chat's own continued: resumed where the agent offers it, else loaded quietly. */
    private fun startSession(connection: AcpConnection, capabilities: JsonObject): JsonObject? {
        val params = JsonObject().apply {
            addProperty("cwd", workDir)
            add("mcpServers", JsonArray())
            // Only to agents that offer it (codex-acp's sessionCapabilities.systemPrompt).
            val prompt = profile.systemPrompt
            if (prompt != null && capabilities.obj("sessionCapabilities")?.obj("systemPrompt") != null) {
                add("systemPrompt", JsonObject().apply {
                    addProperty("mode", "append")
                    add("content", JsonArray().apply { add(textBlock(prompt)) })
                })
            }
        }
        val existing = sessionId
        if (existing != null) {
            params.addProperty("sessionId", existing)
            val canLoad = capabilities.get("loadSession")?.asBoolean == true
            val canResume = capabilities.obj("sessionCapabilities")?.obj("resume") != null
            if (canResume && !(openingPast && canLoad)) {
                return connection.call("session/resume", params, START_SECONDS).takeIf { it.isJsonObject }?.asJsonObject
            }
            if (canLoad) {
                // A past chat being opened is shown as it replays; after a restart the chat already shows it.
                replaying = !openingPast
                translator.replaying = openingPast
                try {
                    return connection.call("session/load", params, START_SECONDS).takeIf { it.isJsonObject }?.asJsonObject
                } finally {
                    replaying = false
                    translator.replaying = false
                }
            }
            LOG.info("${profile.displayName} can't continue session $existing; starting a new one")
            params.remove("sessionId")
        }
        val session = connection.call("session/new", params, START_SECONDS).asJsonObject
        sessionId = session.str("sessionId")
        return session
    }

    private fun stop(started: AcpConnection) {
        started.close()
        if (connection === started) connection = null
    }

    // ---- messages -----------------------------------------------------------------------------------------------

    override fun sendUserMessage(text: String, images: List<Pair<String, String>>) {
        val started = ensureStarted()
        // An edited or retried message continues from a copy of the chat that ends just before it.
        pendingFork?.let { fork(started, it) }
        val prompt = JsonArray().apply {
            images.forEach { (mediaType, data) ->
                add(JsonObject().apply {
                    addProperty("type", "image")
                    addProperty("mimeType", mediaType)
                    addProperty("data", data)
                })
            }
            add(textBlock(text))
        }
        synchronized(lock) {
            // A message sent while the agent works runs as the next turn (see ChatEventReducer.addMessageWhileWorking).
            if (promptRunning) {
                queued.addLast(prompt)
                return
            }
            promptRunning = true
            turnStart = System.currentTimeMillis()
        }
        prompt(started, prompt)
    }

    private fun prompt(started: AcpConnection, prompt: JsonArray) {
        started.request("session/prompt", JsonObject().apply {
            addProperty("sessionId", sessionId)
            add("prompt", prompt)
        }) { result, error -> onPromptDone(started, result, error) }
    }

    /** On the reader thread: ends the turn, or goes on with a follow-up or a message sent meanwhile. */
    private fun onPromptDone(started: AcpConnection, result: JsonElement?, error: AcpConnection.AcpError?) {
        val follow: Pair<String, String>?
        val next: JsonArray?
        val duration: Long
        synchronized(lock) {
            follow = followUp.takeIf { error == null }
            followUp = null
            next = if (follow == null) queued.removeFirstOrNull() else null
            promptRunning = follow != null || next != null
            duration = System.currentTimeMillis() - turnStart
            if (next != null) turnStart = System.currentTimeMillis()
        }
        if (follow != null) {
            // Cursor ends its turn once a plan is accepted: switch mode and ask it to build, in the same turn.
            val (buildMode, message) = follow
            setAgentMode(started, buildMode) { prompt(started, JsonArray().apply { add(textBlock(message)) }) }
            return
        }
        val events = mutableListOf<AgentEvent>()
        val plan = planWritten.also { planWritten = null }
        if (plan != null && error == null) events += offerPlan(plan)
        events += if (error != null) {
            translator.turnFailed(error.message ?: "The agent failed.")
        } else {
            translator.turnEnded(result?.takeIf { it.isJsonObject }?.asJsonObject?.str("stopReason"), duration)
        }
        listener.onEvents(events)
        next?.let { prompt(started, it) }
    }

    /** A plan the agent wrote as a file: shown as a plan card, built by a message when approved. */
    private fun offerPlan(plan: String): AgentEvent.PlanProposed {
        val key = "acp-plan-${requestKeys.incrementAndGet()}"
        pending[key] = Pending(rpcId = null, plan = true)
        return AgentEvent.PlanProposed(key, plan, null, JsonObject().apply { addProperty("plan", plan) })
    }

    override fun interrupt() {
        val started = connection?.takeIf { it.isAlive } ?: return
        synchronized(lock) {
            queued.clear()
            followUp = null
        }
        // The agent's open requests are answered as cancelled, as ACP asks.
        pending.entries.removeIf { (_, request) ->
            request.rpcId?.let { id ->
                val answer = if (request.plan) profile.planAnswer(accepted = false) else outcome("cancelled", null)
                runCatching { started.respond(id, answer) }
            }
            request.rpcId != null
        }
        started.notify("session/cancel", JsonObject().apply { addProperty("sessionId", sessionId) })
    }

    // ---- answers ------------------------------------------------------------------------------------------------

    override fun answerPermission(requestId: String, allow: Boolean, input: JsonObject?, updatedPermissions: JsonArray?, denyMessage: String) {
        val request = pending.remove(requestId) ?: return
        val started = connection?.takeIf { it.isAlive } ?: return
        val rpcId = request.rpcId
        if (request.plan) {
            val plan = input?.str("plan").orEmpty()
            val autoAcceptEdits = updatedPermissions?.any { it.isJsonObject && it.asJsonObject.str("mode") == "acceptEdits" } == true
            val buildMode = profile.buildMode(autoAcceptEdits)
            val chatMode = AgentEvent.ModeReported(if (autoAcceptEdits) "acceptEdits" else "default")
            if (allow) mode = PermissionMode.fromCli(chatMode.mode)
            if (rpcId != null && request.options != null) {
                // A plan the agent asked permission to carry out (Codex's "Implement this plan?"): it builds it in
                // the same turn once allowed, in the mode the chat builds in.
                if (allow) {
                    applyAgentMode(started, buildMode)
                    listener.onEvents(listOf(chatMode))
                }
                val options = request.options.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject }
                val chosen = options.firstOrNull { it.str("kind") == if (allow) "allow_once" else "reject_once" }
                started.respond(rpcId, if (chosen == null) outcome("cancelled", null) else outcome("selected", chosen.str("optionId")))
            } else if (rpcId != null) {
                // The agent is waiting on its plan request: once it ends its turn, the build follows in the same turn.
                if (allow) synchronized(lock) { followUp = buildMode to profile.buildPrompt(plan) }
                started.respond(rpcId, profile.planAnswer(allow))
                if (allow) listener.onEvents(listOf(chatMode))
            } else if (allow) {
                // The plan came as a file at the end of a turn: building is a new turn.
                listener.onEvents(listOf(chatMode, AgentEvent.TurnStarted("Building…")))
                applyAgentMode(started, buildMode)
                sendUserMessage(profile.buildPrompt(plan), emptyList())
            }
            return
        }
        rpcId ?: return
        val options = request.options?.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject }.orEmpty()
        fun kind(vararg kinds: String) = kinds.firstNotNullOfOrNull { kind -> options.firstOrNull { it.str("kind") == kind } }
        val chosen = when {
            !allow -> kind("reject_once", "reject_always")
            else -> updatedPermissions?.firstOrNull { it.isJsonObject && it.asJsonObject.str("optionId") != null }?.asJsonObject
                ?: kind("allow_once", "allow_always")
        }
        started.respond(rpcId, if (chosen == null) outcome("cancelled", null) else outcome("selected", chosen.str("optionId")))
    }

    // ---- settings -----------------------------------------------------------------------------------------------

    override fun setMode(mode: PermissionMode) {
        this.mode = mode
        connection?.takeIf { it.isAlive && sessionId != null }?.let { applyMode(it, mode) }
    }

    private fun applyMode(started: AcpConnection, mode: PermissionMode) {
        applyAgentMode(started, profile.modeFor(mode))
        // Settings that go with the mode (Codex plans through its collaboration_mode option).
        profile.modeOptions(mode).forEach { (option, value) ->
            if (modeOptions[option] == value) return@forEach
            runCatching {
                started.call("session/set_config_option", JsonObject().apply {
                    addProperty("sessionId", sessionId)
                    addProperty("configId", option)
                    addProperty("value", value)
                }, SETTING_SECONDS)
            }.onSuccess { modeOptions[option] = value }
                .onFailure { LOG.warn("${profile.displayName} didn't set $option to $value", it) }
        }
    }

    // The mode options last set, so they're only sent when they change.
    private val modeOptions = ConcurrentHashMap<String, String>()

    @Synchronized
    private fun applyAgentMode(started: AcpConnection, target: String) {
        if (target == agentMode) return
        runCatching { started.call("session/set_mode", modeParams(target), SETTING_SECONDS) }
            .onSuccess { agentMode = target }
            .onFailure { LOG.warn("${profile.displayName} didn't switch to mode $target", it) }
    }

    /** From the reader thread, which can't wait for the answer: switches mode, then runs [then]. */
    private fun setAgentMode(started: AcpConnection, target: String, then: () -> Unit) {
        if (target == agentMode) return then()
        started.request("session/set_mode", modeParams(target)) { _, error ->
            if (error == null) agentMode = target else LOG.warn("${profile.displayName} didn't switch to mode $target: ${error.message}")
            then()
        }
    }

    private fun modeParams(target: String) = JsonObject().apply {
        addProperty("sessionId", sessionId)
        addProperty("modeId", target)
    }

    /** A model from the agent's own list (see [AgentEvent.ModelsReported]); applies now, or when the session starts. */
    override fun setModel(value: String) {
        model = value.takeUnless { it == DEFAULT_MODEL }
        val started = connection?.takeIf { it.isAlive && sessionId != null } ?: return
        model?.let { applyModel(started, it) }
    }

    private fun applyModel(started: AcpConnection, value: String) {
        val params = JsonObject().apply { addProperty("sessionId", sessionId) }
        val option = profile.modelOption
        runCatching {
            if (option != null) {
                started.call("session/set_config_option", params.apply {
                    addProperty("configId", option)
                    addProperty("value", value)
                }, SETTING_SECONDS)
            } else {
                started.call("session/set_model", params.apply { addProperty("modelId", value) }, SETTING_SECONDS)
            }
        }.onFailure { LOG.info("${profile.displayName} has no model $value: ${it.message}") }
    }

    override fun setEffort(level: String?) {
        effort = level
        val started = connection?.takeIf { it.isAlive && sessionId != null } ?: return
        level?.let { applyEffort(started, it) }
    }

    private fun applyEffort(started: AcpConnection, level: String) {
        val option = profile.effortOption ?: return
        runCatching {
            started.call("session/set_config_option", JsonObject().apply {
                addProperty("sessionId", sessionId)
                addProperty("configId", option)
                addProperty("value", profile.effortValue(level))
            }, SETTING_SECONDS)
        }.onFailure { LOG.info("${profile.displayName} didn't take effort $level: ${it.message}") }
    }

    // ---- lifecycle ----------------------------------------------------------------------------------------------

    override fun resume(id: String) {
        check(connection?.isAlive != true) { "The chat has already started" }
        sessionId = id
    }

    // Set while a past chat is opened, so its replay reaches the chat.
    @Volatile
    private var openingPast = false

    override fun openPast(id: String): Boolean {
        resume(id)
        openingPast = true
        try {
            ensureStarted()
        } finally {
            openingPast = false
        }
        listener.onEvents(translator.endReplay())
        return true
    }

    override val canForkAtMessage get() = profile.forksAtMessages

    /** A message can be gone back to at its cursor, or before the first message (a new session). */
    override fun canForkAt(point: String?, first: Boolean) = profile.forksAtMessages && (point != null || first)

    // The cursor the next message forks the session at (forkAt), for an agent that forks at messages.
    @Volatile
    private var pendingFork: String? = null

    /**
     * Starting over (null) begins a new session. An agent that forks at messages (Codex) forks at [uuid], its cursor,
     * with the next message; others can't go back to a message, and the chat continues as it is.
     */
    override fun forkAt(uuid: String?) {
        if (uuid == null) {
            restart()
            sessionId = null
            pendingFork = null
            return
        }
        if (!profile.forksAtMessages) {
            LOG.info("${profile.displayName} can't continue from an earlier message; the chat continues as it is")
            return
        }
        pendingFork = uuid
    }

    /** `session/fork` at [cursor]: the chat continues in the copy, which ends just before that message. */
    private fun fork(started: AcpConnection, cursor: String) {
        val params = JsonObject().apply {
            addProperty("sessionId", sessionId)
            addProperty("cwd", workDir)
            add("mcpServers", JsonArray())
            addProperty("cursorId", cursor)
        }
        val forked = started.call("session/fork", params, START_SECONDS).asJsonObject
        sessionId = forked.str("sessionId") ?: throw IOException("${profile.displayName} didn't fork the chat.")
        pendingFork = null
        LOG.info("${profile.displayName} forked at $cursor into $sessionId")
        // The copy is a session of its own: give it the chat's settings.
        agentMode = forked.obj("modes")?.str("currentModeId")
        modeOptions.clear()
        mode?.let { applyMode(started, it) }
        model?.let { applyModel(started, it) }
        effort?.let { applyEffort(started, it) }
    }

    @Synchronized
    override fun restart() {
        connection?.let(::stop)
        pending.clear()
        synchronized(lock) {
            promptRunning = false
            queued.clear()
            followUp = null
        }
        agentMode = null
    }

    override fun stopTask(taskId: String) = Unit

    override fun dispose() {
        disposed = true
        connection?.close()
        connection = null
    }

    // ---- the agent's messages -----------------------------------------------------------------------------------

    override fun onNotification(method: String, params: JsonObject) {
        if (method != "session/update" || replaying) return
        val update = params.obj("update") ?: return
        // `content` is an array for tool calls and an object for message chunks.
        val diffs = update.arr("content")
            ?.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject?.takeIf { c -> c.str("type") == "diff" } }.orEmpty()
        val planDiff = diffs.firstOrNull { diff -> diff.str("path")?.let(profile::isPlanFile) == true }
        // The file as written: Copilot's diff of a revised plan holds only the lines around the change.
        if (planDiff != null && update.str("status") == "completed") {
            planWritten = planDiff.str("path")?.let(::File)?.takeIf { it.isFile }?.readText() ?: planDiff.str("newText")
        }
        val events = translator.update(update).map { event ->
            // The agent's plan file isn't one of the project's changes.
            if (event is AgentEvent.ToolFinished && event.filePath?.let(profile::isPlanFile) == true) event.copy(raw = null) else event
        }
        if (events.isNotEmpty()) listener.onEvents(events)
    }

    override fun onRequest(id: JsonElement, method: String, params: JsonObject) {
        val started = connection ?: return
        try {
            when {
                method == "session/request_permission" -> {
                    val key = "acp-${requestKeys.incrementAndGet()}"
                    val event = translator.permission(key, params)
                    pending[key] = Pending(id, options = params.arr("options"), plan = event is AgentEvent.PlanProposed)
                    listener.onEvents(listOf(event))
                }
                method in profile.noticeRequests -> started.respond(id, JsonObject())
                method == "fs/read_text_file" -> started.respond(id, readFile(params))
                method == "fs/write_text_file" -> {
                    writeFile(params)
                    started.respond(id, null)
                }
                else -> {
                    val plan = profile.planRequest(method, params)
                    if (plan == null) {
                        started.respondError(id, AcpConnection.METHOD_NOT_FOUND, "Method not found: $method")
                        return
                    }
                    val key = "acp-${requestKeys.incrementAndGet()}"
                    pending[key] = Pending(id, plan = true)
                    listener.onEvents(listOf(plan.copy(requestId = key)))
                }
            }
        } catch (e: Exception) {
            runCatching { started.respondError(id, AcpConnection.INTERNAL_ERROR, e.message ?: e.toString()) }
        }
    }

    override fun onExit(exitCode: Int, stderr: String) {
        connection = null
        if (!disposed) listener.onExit(exitCode, stderr)
    }

    companion object {
        private val LOG = logger<AcpSession>()

        /** [extra] client capabilities are the profile's own (Codex's `session.cursors`). */
        fun initializeParams(extra: JsonObject? = null) = JsonObject().apply {
            addProperty("protocolVersion", PROTOCOL_VERSION)
            add("clientCapabilities", JsonObject().apply {
                add("fs", JsonObject().apply {
                    addProperty("readTextFile", true)
                    addProperty("writeTextFile", true)
                })
                addProperty("terminal", false)
                extra?.entrySet()?.forEach { (key, value) -> add(key, value.deepCopy()) }
            })
            // Cursor rejects an initialize without clientInfo.version ("Invalid params").
            add("clientInfo", JsonObject().apply {
                addProperty("name", "agent-chat-suite")
                addProperty("title", "Agent Chat Suite")
                addProperty("version", pluginVersion)
            })
        }

        /** The models each agent offered in its latest session, by profile id. */
        private val catalogs = ConcurrentHashMap<String, AgentEvent.ModelsReported>()
        private const val PROTOCOL_VERSION = 1
        private const val START_SECONDS = 120L
        private const val SETTING_SECONDS = 30L

        /** The `<version>` the build writes into plugin.xml (the platform's lookups for it are internal API). */
        private val pluginVersion: String by lazy {
            runCatching {
                AcpSession::class.java.classLoader.getResource("META-INF/plugin.xml")?.readText()
                    ?.let { Regex("<version>([^<]+)</version>").find(it)?.groupValues?.get(1)?.trim() }
            }.getOrNull() ?: "dev"
        }

        private fun textBlock(text: String) = JsonObject().apply {
            addProperty("type", "text")
            addProperty("text", text)
        }

        private fun outcome(outcome: String, optionId: String?) = JsonObject().apply {
            add("outcome", JsonObject().apply {
                addProperty("outcome", outcome)
                optionId?.let { addProperty("optionId", it) }
            })
        }

        /** `fs/read_text_file`: [line] is 1-based; [limit] lines from there. */
        private fun readFile(params: JsonObject): JsonObject {
            val lines = File(params.str("path") ?: throw IOException("No path")).readText().split("\n")
            val start = ((params.get("line")?.takeIf { it.isJsonPrimitive }?.asInt ?: 1) - 1).coerceIn(0, lines.size)
            val limit = params.get("limit")?.takeIf { it.isJsonPrimitive }?.asInt
            val end = limit?.let { (start + it).coerceAtMost(lines.size) } ?: lines.size
            return JsonObject().apply { addProperty("content", lines.subList(start, end).joinToString("\n")) }
        }

        private fun writeFile(params: JsonObject) {
            val file = File(params.str("path") ?: throw IOException("No path"))
            file.parentFile?.mkdirs()
            file.writeText(params.str("content").orEmpty())
        }
    }
}

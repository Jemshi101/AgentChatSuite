package `in`.bleuphoenix.agentchat.cli

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AlwaysAllowOption
import `in`.bleuphoenix.agentchat.agent.McpStatus
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import `in`.bleuphoenix.agentchat.agent.TaskStatus

/**
 * Turns the Claude CLI's stream-json events (see docs/PROTOCOL.md), and the entries of its session transcripts,
 * into [AgentEvent]s. One per chat: it remembers which messages were streamed, the task-tool calls waiting for their
 * results and the session's model.
 */
class ClaudeEventTranslator {

    private var currentMessageId: String? = null
    private val streamedMessages = HashSet<String>()

    // Task-tool calls waiting for their results (tool_use id to name and input); they update the to-do list.
    private val taskCalls = HashMap<String, Pair<String, JsonObject>>()

    // The session's main model, for picking its context window out of the usage report.
    private var model: String? = null

    fun translate(event: JsonObject): List<AgentEvent> {
        // Sub-agent output is summarised by its Task tool call instead of shown inline.
        if (event.has("parent_tool_use_id") && !event.get("parent_tool_use_id").isJsonNull) return emptyList()
        val out = mutableListOf<AgentEvent>()
        if (event.str("type") == "assistant" || event.str("type") == "user") event.str("uuid")?.let { out += AgentEvent.ForkPoint(it) }
        when (event.str("type")) {
            "system" -> onSystem(event, out)
            "stream_event" -> event.obj("event")?.let { onStreamEvent(it, out) }
            "assistant" -> event.str("error")?.let { onAssistantError(it, event.obj("message"), out) }
                ?: event.obj("message")?.let { onAssistant(it, out) }
            "user" -> event.obj("message")?.let { onToolResults(it, event.obj("tool_use_result"), out) }
            "control_request" -> event.obj("request")
                ?.takeIf { it.str("subtype") == "can_use_tool" }
                ?.let { request -> event.str("request_id")?.let { onPermissionRequest(it, request, out) } }
            "result" -> out += onResult(event)
            "conversation_reset" -> {
                streamedMessages.clear()
                taskCalls.clear()
                out += AgentEvent.ConversationReset
            }
        }
        return out
    }

    private fun onSystem(event: JsonObject, out: MutableList<AgentEvent>) {
        // `init` and `status` events report the current mode, including changes from "Allow always".
        event.str("permissionMode")?.let { out += AgentEvent.ModeReported(it) }
        when (event.str("subtype")) {
            "init" -> {
                event.str("model")?.let {
                    model = it
                    out += AgentEvent.ModelReported(it)
                }
                event.getAsJsonArray("mcp_servers")?.let { out += AgentEvent.McpServersReported(McpStatus.list(it)) }
                out += AgentEvent.SessionStarted
            }
            "commands_changed" -> out += AgentEvent.CommandsChanged(CliCatalog.commands(event.getAsJsonArray("commands")))
            "task_started", "task_progress", "task_updated", "task_notification" -> {
                onBackgroundEvent(event, out)
                onSubagentEvent(event, out)
            }
            "background_tasks_changed" -> onBackgroundList(event, out)
            "status" -> {
                when (event.str("status")) {
                    "requesting" -> out += AgentEvent.Status("Thinking…")
                    "compacting" -> out += AgentEvent.Status("Compacting the conversation…")
                }
                if (event.str("compact_result") == "failed") {
                    val reason = event.str("compact_error")?.trim()?.takeIf { it.isNotEmpty() }
                    out += AgentEvent.Notice("Couldn't compact the conversation${reason?.let { ": $it" } ?: "."}", isError = true)
                }
            }
            "compact_boundary" -> out += onCompacted(event)
            "permission_denied" -> out += AgentEvent.Notice(event.str("message") ?: "Permission denied", isError = true)
        }
    }

    /**
     * The CLI replaced the conversation so far with a summary. The stream reports `compact_metadata` with snake_case
     * keys; session transcripts (see TranscriptReplay) store `compactMetadata` in camelCase.
     */
    private fun onCompacted(event: JsonObject): AgentEvent {
        val stream = event.obj("compact_metadata")
        val metadata = stream ?: event.obj("compactMetadata") ?: JsonObject()
        fun tokens(snake: String, camel: String) =
            metadata.get(if (stream != null) snake else camel)?.takeIf { it.isJsonPrimitive }?.asLong
        return AgentEvent.Compacted(
            automatic = metadata.str("trigger") != "manual",
            before = tokens("pre_tokens", "preTokens"),
            after = tokens("post_tokens", "postTokens"),
        )
    }

    private fun onStreamEvent(event: JsonObject, out: MutableList<AgentEvent>) {
        when (event.str("type")) {
            "message_start" -> currentMessageId = event.obj("message")?.str("id")
            "content_block_start" -> {
                val block = event.obj("content_block") ?: return
                when (block.str("type")) {
                    "text" -> {
                        currentMessageId?.let(streamedMessages::add)
                        out += AgentEvent.TextStarted(blockKey(event))
                    }
                    "tool_use" -> out += AgentEvent.Status("Preparing ${block.str("name")}…")
                }
            }
            "content_block_delta" -> {
                val delta = event.obj("delta") ?: return
                if (delta.str("type") != "text_delta") return
                out += AgentEvent.TextDelta(blockKey(event), delta.str("text").orEmpty())
            }
        }
    }

    private fun blockKey(event: JsonObject) = "$currentMessageId:${event.get("index")?.asInt}"

    /** A message the CLI made up for a failed request ("Not logged in · Please run /login"), which the result repeats. */
    private fun onAssistantError(error: String, message: JsonObject?, out: MutableList<AgentEvent>) {
        val text = message?.getAsJsonArray("content")
            ?.mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject?.takeIf { b -> b.str("type") == "text" }?.str("text") }
            ?.joinToString("\n")
            .orEmpty()
        out += AgentEvent.ReplyFailed(text, error, authRequired = error == AUTH_FAILED)
    }

    private fun onAssistant(message: JsonObject, out: MutableList<AgentEvent>) {
        val messageId = message.str("id")
        message.obj("usage")?.let { usage ->
            val used = listOf("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens", "output_tokens")
                .sumOf { usage.get(it)?.takeIf { v -> v.isJsonPrimitive }?.asLong ?: 0L }
            if (used > 0) out += AgentEvent.ContextUsed(used)
        }
        message.getAsJsonArray("content")?.forEach { element ->
            val block = element.asJsonObject
            when (block.str("type")) {
                "text" -> if (messageId !in streamedMessages) out += AgentEvent.Text(block.str("text").orEmpty())
                // Task-tool calls only update the to-do list above the message box.
                "tool_use" -> if (block.str("name") in TASK_TOOLS) {
                    block.str("id")?.let { taskCalls[it] = block.str("name")!! to (block.obj("input") ?: JsonObject()) }
                    out += AgentEvent.Status("Updating tasks…")
                } else if (block.str("name") != PLAN_TOOL && block.str("name") !in HIDDEN_TOOLS) {
                    // The plan tool shows as a plan card when its permission request arrives, not as a tool call.
                    val name = block.str("name") ?: "Tool"
                    val input = block.obj("input")
                    out += AgentEvent.ToolStarted(
                        id = block.str("id"),
                        name = name,
                        summary = toolSummary(input),
                        input = input,
                        filePath = input?.str("file_path") ?: input?.str("notebook_path"),
                        diffable = name in DIFFABLE_AFTER && input != null,
                        isAgent = name in AGENT_TOOLS,
                        agentType = input?.str("subagent_type"),
                        isShell = name == "Bash",
                    )
                }
            }
        }
    }

    private fun onToolResults(message: JsonObject, toolUseResult: JsonObject?, out: MutableList<AgentEvent>) {
        val content = message.get("content")?.takeIf { it.isJsonArray }?.asJsonArray ?: return
        content.forEach { element ->
            val part = element.asJsonObject
            if (part.str("type") != "tool_result") return@forEach
            val id = part.str("tool_use_id")
            val isError = part.get("is_error")?.asBoolean == true
            taskCalls.remove(id)?.let { (name, input) -> if (!isError) updateTasks(name, input, toolUseResult, out) }
            val text = resultText(part.get("content"))
            // A background shell command: its result names the file its output goes to.
            val backgroundTaskId = toolUseResult?.str("backgroundTaskId")
            val outputFile = backgroundTaskId?.let { OUTPUT_FILE.find(text.ifEmpty { "(no output)" })?.groupValues?.get(1)?.trimEnd('.') }
            out += AgentEvent.ToolFinished(id, text, isError, toolUseResult, backgroundTaskId, outputFile)
        }
        out += AgentEvent.Status("Thinking…")
    }

    /** Applies a task tool's call to the to-do list (see docs/PROTOCOL.md for the shapes). */
    private fun updateTasks(name: String, input: JsonObject, result: JsonObject?, out: MutableList<AgentEvent>) {
        when (name) {
            "TaskCreate" -> {
                val id = result?.obj("task")?.str("id") ?: return
                out += AgentEvent.TodoAdded(id, input.str("subject").orEmpty(), input.str("activeForm"))
            }
            "TaskUpdate" -> {
                val id = input.str("taskId") ?: return
                if (input.str("status") == "deleted") {
                    out += AgentEvent.TodoRemoved(id)
                    return
                }
                val status = when (input.str("status")) {
                    "pending" -> TaskStatus.Pending
                    "in_progress" -> TaskStatus.InProgress
                    "completed" -> TaskStatus.Completed
                    else -> null
                }
                out += AgentEvent.TodoUpdated(id, input.str("subject"), input.str("activeForm"), status)
            }
        }
    }

    /** Sub-agent progress: the CLI reports what the agent is doing and its usage so far. */
    private fun onSubagentEvent(event: JsonObject, out: MutableList<AgentEvent>) {
        val toolId = event.str("tool_use_id") ?: return
        val usage = event.obj("usage")
        out += AgentEvent.SubagentProgress(
            toolId = toolId,
            agentType = event.str("subagent_type"),
            activity = event.str("description")?.takeIf { event.str("subtype") == "task_progress" },
            toolUses = usage?.get("tool_uses")?.asInt,
            tokens = usage?.get("total_tokens")?.asLong,
            done = event.str("subtype") == "task_notification" || event.obj("patch")?.str("status") == "completed",
        )
    }

    /** Background shell commands and agents: started, progress, finished (see docs/PROTOCOL.md). */
    private fun onBackgroundEvent(event: JsonObject, out: MutableList<AgentEvent>) {
        val id = event.str("task_id") ?: return
        when (event.str("subtype")) {
            "task_started" -> if (event.get("is_backgrounded")?.asBoolean == true) {
                out += AgentEvent.BackgroundStarted(id, event.str("task_type") ?: "", event.str("description").orEmpty())
            }
            "task_progress" -> out += AgentEvent.BackgroundActivity(id, event.str("description"))
            "task_updated" -> event.obj("patch")?.str("status")?.let { out += AgentEvent.BackgroundFinished(id, it, announce = false) }
            "task_notification" ->
                out += AgentEvent.BackgroundFinished(id, event.str("status").orEmpty(), announce = true, outputFile = event.str("output_file"))
        }
    }

    /** The CLI's full list of running background tasks. */
    private fun onBackgroundList(event: JsonObject, out: MutableList<AgentEvent>) {
        val running = event.get("tasks")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject } ?: return
        out += AgentEvent.BackgroundRunning(running.mapNotNull { task ->
            task.str("task_id")?.let { AgentEvent.BackgroundStarted(it, task.str("task_type") ?: "", task.str("description").orEmpty()) }
        })
    }

    private fun onPermissionRequest(requestId: String, request: JsonObject, out: MutableList<AgentEvent>) {
        val toolName = request.str("tool_name") ?: "a tool"
        val input = request.obj("input")
        if (toolName == PLAN_TOOL && input != null) {
            out += AgentEvent.PlanProposed(requestId, input.str("plan").orEmpty(), input.str("planFilePath"), input)
            return
        }
        val alwaysOptions = request.get("permission_suggestions")
            ?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject?.let(::alwaysAllowOption) }
            .orEmpty()
        out += AgentEvent.PermissionRequested(
            requestId = requestId,
            toolName = toolName,
            displayName = request.str("display_name") ?: toolName,
            detail = request.str("description") ?: toolSummary(input),
            // Why the CLI asked (e.g. no matching rule, path outside the project): explains repeat prompts.
            reason = request.str("decision_reason_type"),
            input = input,
            alwaysOptions = alwaysOptions,
            reviewable = toolName in REVIEWABLE_BEFORE && input != null,
        )
    }

    private fun onResult(result: JsonObject): AgentEvent {
        // Reaching the turn limit set in Settings is a pause, not a failure.
        val turnLimit = result.str("subtype") == "error_max_turns"
        // The context window comes with the usage report; prefer the session's own model.
        val window = result.obj("modelUsage")?.let { usage ->
            val windows = usage.entrySet().mapNotNull { (name, value) ->
                value.takeIf { it.isJsonObject }?.asJsonObject?.get("contextWindow")?.asLong?.let { name to it }
            }
            windows.firstOrNull { it.first == model }?.second ?: windows.maxOfOrNull { it.second }
        }
        return AgentEvent.TurnEnded(
            failed = !turnLimit && (result.get("is_error")?.asBoolean == true || result.str("subtype") != "success"),
            turnLimit = turnLimit,
            turns = result.get("num_turns")?.takeIf { it.isJsonPrimitive }?.asString,
            message = result.str("result"),
            subtype = result.str("subtype"),
            durationMs = result.get("duration_ms")?.asLong,
            apiDurationMs = result.get("duration_api_ms")?.asLong,
            costUsd = result.get("total_cost_usd")?.asDouble,
            contextWindow = window,
        )
    }

    private companion object {
        /** The tool Claude calls to present a plan and leave plan mode. */
        const val PLAN_TOOL = "ExitPlanMode"

        // The `error` of the message the CLI sends when it isn't signed in.
        const val AUTH_FAILED = "authentication_failed"

        /** "Output is being written to: <path>" in a background shell command's result. */
        val OUTPUT_FILE = Regex("""Output is being written to: (\S+)""")

        val TASK_TOOLS = TaskTools.NAMES.toSet()

        /** Claude's own plumbing (loading deferred tools), not worth a card. */
        val HIDDEN_TOOLS = setOf("ToolSearch")

        /** Sub-agent tools: called Agent in current CLIs, Task in older ones. */
        val AGENT_TOOLS = setOf("Agent", "Task")

        // Write isn't offered after the fact: once written, the file already equals the new content.
        val DIFFABLE_AFTER = setOf("Edit", "MultiEdit")
        val REVIEWABLE_BEFORE = setOf("Edit", "MultiEdit", "Write")

        fun JsonObject.str(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
        fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject

        fun toolSummary(input: JsonObject?): String {
            if (input == null) return ""
            return listOf("command", "file_path", "notebook_path", "pattern", "url", "query", "description", "skill")
                .firstNotNullOfOrNull { input.str(it) }
                .orEmpty()
        }

        /**
         * Turns a CLI permission suggestion into a button whose label says where it applies (several can appear on
         * one prompt) and a one-line description of what it allows.
         */
        fun alwaysAllowOption(suggestion: JsonObject): AlwaysAllowOption? {
            val destination = suggestion.str("destination")
            return when (suggestion.str("type")) {
                "setMode" -> when (val mode = suggestion.str("mode")) {
                    "acceptEdits" -> AlwaysAllowOption("Allow all edits", "File edits in this chat no longer ask.", suggestion)
                    null -> null
                    else -> AlwaysAllowOption("Switch to ${PermissionMode.fromCli(mode).label}", "Changes this chat's mode.", suggestion)
                }
                "addRules" -> {
                    if (suggestion.str("behavior") != "allow") return null
                    val rules = suggestion.getAsJsonArray("rules")
                        ?.mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject }
                        ?.joinToString(", ") { rule ->
                            val tool = rule.str("toolName").orEmpty()
                            rule.str("ruleContent")?.let { "$tool($it)" } ?: tool
                        }
                        .orEmpty()
                    val (label, where) = when (destination) {
                        "localSettings" -> "Always allow in project" to "saved in .claude/settings.local.json"
                        "projectSettings" -> "Always allow for team" to "saved in .claude/settings.json, shared"
                        "userSettings" -> "Always allow everywhere" to "saved in ~/.claude/settings.json"
                        else -> "Allow for this chat" to "until this chat closes"
                    }
                    AlwaysAllowOption(label, "$rules · $where", suggestion)
                }
                else -> null
            }
        }

        fun resultText(content: JsonElement?): String = when {
            content == null || content.isJsonNull -> ""
            content.isJsonPrimitive -> content.asString
            content.isJsonArray -> content.asJsonArray
                .mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject }
                .filter { it.str("type") == "text" }
                .joinToString("\n") { it.str("text").orEmpty() }
            else -> content.toString()
        }
    }
}

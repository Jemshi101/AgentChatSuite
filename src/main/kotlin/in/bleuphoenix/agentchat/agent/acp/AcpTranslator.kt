package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AlwaysAllowOption
import `in`.bleuphoenix.agentchat.agent.ModelOption
import `in`.bleuphoenix.agentchat.agent.SlashCommand
import `in`.bleuphoenix.agentchat.agent.TaskStatus

/**
 * Turns an ACP agent's `session/update` notifications and permission requests into [AgentEvent]s (see
 * docs/PROTOCOL-acp.md). One per chat.
 *
 * Tool calls get the names the chat already knows (`Edit`, `Bash`, `Read`, `Grep`, …) from their ACP `kind`, and
 * inputs with the fields it reads (`command`, `file_path`, and for edits `old_string` / `new_string`), so review,
 * read-only approval and Ask mode work as they do for Claude. A finished edit reports the file before the change as
 * `originalFile`, as Claude's `tool_use_result` does.
 */
class AcpTranslator(
    /** A file's text now, for edits reported as snippets (Codex); null when it can't be read. */
    private val readFile: (String) -> String? = { path -> runCatching { java.io.File(path).readText() }.getOrNull() },
) {

    private class Tool(var kind: String?, var title: String?, var rawInput: JsonObject?, var locations: JsonArray?) {
        var started = false
        var finished = false

        /** `diff` content sent before the call finished: Codex's snippets of the change, applied once it finishes. */
        var hunks: List<JsonObject> = emptyList()

        /** A command's output and exit code, as Codex streams them in `_meta`. */
        val output = StringBuilder()
        var exitCode: Int? = null
    }

    private val tools = HashMap<String, Tool>()

    // The reply text block being streamed; a tool call or thought ends it.
    private var textId: String? = null
    private var texts = 0

    // ACP plans replace the whole list each time; to-dos are matched by position.
    private var todos = emptyList<Pair<String, TaskStatus>>()

    /** The context window from `usage_update`, reported with the turn's end. */
    private var contextWindow: Long? = null

    /**
     * A past chat is being replayed (`session/load`): the user's messages are shown, and edits aren't reported for
     * review, since they were made before.
     */
    @Volatile
    var replaying = false

    // The replayed user message being assembled from its chunks.
    private val userText = StringBuilder()

    fun update(update: JsonObject): List<AgentEvent> {
        val out = mutableListOf<AgentEvent>()
        if (update.str("sessionUpdate") == "user_message_chunk") {
            if (replaying) {
                textId = null
                update.obj("content")?.takeIf { it.str("type") == "text" }?.str("text")?.let(userText::append)
            }
            return out
        }
        flushUser(out)
        when (update.str("sessionUpdate")) {
            "agent_message_chunk" -> update.obj("content")?.takeIf { it.str("type") == "text" }?.str("text")?.let { text ->
                val id = textId ?: "acp-text-${++texts}".also {
                    textId = it
                    out += AgentEvent.TextStarted(it)
                }
                out += AgentEvent.TextDelta(id, text)
            }
            "agent_thought_chunk" -> {
                textId = null
                out += AgentEvent.Status("Thinking…")
            }
            "tool_call", "tool_call_update" -> {
                textId = null
                onTool(update, out)
            }
            "plan" -> onPlan(update.arr("entries") ?: JsonArray(), out)
            "available_commands_update" -> out += AgentEvent.CommandsChanged(
                update.arr("availableCommands").orEmpty().map { command ->
                    SlashCommand(command.str("name").orEmpty(), command.str("description").orEmpty(), command.obj("input")?.str("hint").orEmpty())
                },
            )
            // Codex announces, as each message's turn starts, a cursor to fork the session at just before it.
            "cursor_update" -> if (!replaying && update.obj("capabilities")?.obj("fork") != null) {
                update.str("cursorId")?.let { out += AgentEvent.MessageCursor(it) }
            }
            "usage_update" -> {
                update.long("size")?.let { contextWindow = it }
                update.long("used")?.let { out += AgentEvent.ContextUsed(it) }
            }
            // Cursor and Antigravity name the chat; Codex and Copilot send its first message first.
            "session_info_update" -> if (!replaying) {
                update.str("title")?.trim()?.takeIf { it.isNotEmpty() }?.let { out += AgentEvent.TitleReported(it) }
            }
            // The chat's own mode is the source of truth.
        }
        return out
    }

    /** The end of a replay: the last user message, if the chat ended on one. */
    fun endReplay(): List<AgentEvent> {
        textId = null
        return mutableListOf<AgentEvent>().also(::flushUser)
    }

    private fun flushUser(out: MutableList<AgentEvent>) {
        if (userText.isEmpty()) return
        out += AgentEvent.UserMessage(userText.toString())
        userText.setLength(0)
    }

    private fun onTool(update: JsonObject, out: MutableList<AgentEvent>) {
        val id = update.str("toolCallId") ?: return
        // A new call reusing a finished call's id starts over.
        if (update.str("sessionUpdate") == "tool_call" && tools[id]?.finished == true) tools.remove(id)
        val tool = tools.getOrPut(id) { Tool(null, null, null, null) }
        update.str("kind")?.let { tool.kind = it }
        update.str("title")?.let { tool.title = it }
        update.obj("rawInput")?.let { tool.rawInput = it }
        update.arr("locations")?.let { tool.locations = it }
        if (!tool.started) {
            tool.started = true
            val input = input(tool, diff(update))
            out += AgentEvent.ToolStarted(
                id = id,
                name = name(tool),
                summary = tool.title.orEmpty(),
                input = input,
                filePath = input.str("file_path"),
                diffable = false,
                isShell = tool.kind == "execute",
            )
        }
        val status = update.str("status")
        val done = status == "completed" || status == "failed"
        if (!done && !tool.finished) diffs(update).takeIf { it.isNotEmpty() }?.let { tool.hunks = it }
        update.obj("_meta")?.let { meta ->
            meta.obj("terminal_output_delta")?.str("data")?.let(tool.output::append)
            meta.obj("terminal_exit")?.long("exit_code")?.let { tool.exitCode = it.toInt() }
        }
        update.obj("rawOutput")?.let { raw ->
            raw.long("exit_code")?.let { tool.exitCode = it.toInt() }
            // Copilot's: {contents: [{type: shell_exit, exitCode}]}.
            raw.arr("contents").orEmpty().firstOrNull { it.str("type") == "shell_exit" }?.long("exitCode")
                ?.let { tool.exitCode = it.toInt() }
        }
        if (done && !tool.finished) {
            tool.finished = true
            var text = resultText(update).ifEmpty { tool.output.toString().trimEnd() }
            // Copilot ends a command's output with "<shellId: N completed with exit code X>".
            SHELL_EXIT.find(text)?.let { m ->
                if (tool.exitCode == null) tool.exitCode = m.groupValues[1].toIntOrNull()
                text = text.removeRange(m.range).trimEnd()
            }
            val isError = status == "failed" || (tool.kind == "execute" && tool.exitCode?.let { it != 0 } == true)
            val diff = diff(update)
            if (diff == null && tool.hunks.isNotEmpty() && !replaying) {
                // Snippets of the change (Codex's apply_patch): each file's text before it, worked back from now.
                tool.hunks.groupBy { it.str("path") }.forEach { (path, hunks) ->
                    out += AgentEvent.ToolFinished(id, text, isError, raw = path?.let { before(it, hunks) }, filePath = path)
                }
                return
            }
            val raw = diff?.takeUnless { replaying }?.let(::completedBefore)
            out += AgentEvent.ToolFinished(
                id = id,
                text = text,
                isError = isError,
                raw = raw,
                filePath = diff?.str("path"),
            )
        }
    }

    /**
     * The review baseline from a finished edit's [diff]: Cursor's and Antigravity's hold the whole file, Copilot's only
     * the lines around the change. When `newText` isn't the whole file now, it's put back to `oldText` in the file.
     */
    private fun completedBefore(diff: JsonObject): JsonObject {
        val old = diff.str("oldText") ?: return JsonObject().apply { addProperty("type", "create") }
        val new = diff.str("newText").orEmpty()
        val now = diff.str("path")?.let(readFile)
        val before = if (now == null || now == new || new.isEmpty() || new !in now) old else now.replaceFirst(new, old)
        return JsonObject().apply { addProperty("originalFile", before) }
    }

    /**
     * The review baseline for [path] from Codex's snippets: a new file, or the file as it was, found by putting each
     * snippet's `oldText` back in place of its `newText` in the file as it is now. Null when that doesn't match.
     */
    private fun before(path: String, hunks: List<JsonObject>): JsonObject? {
        val kinds = hunks.map { it.obj("_meta")?.str("kind") }
        if (kinds.all { it == "add" }) return JsonObject().apply { addProperty("type", "create") }
        if (kinds.any { it == "delete" }) return null
        var text = readFile(path) ?: return null
        for (hunk in hunks.asReversed()) {
            val old = hunk.str("oldText") ?: return null
            val new = hunk.str("newText") ?: return null
            val at = text.indexOf(new).takeIf { it >= 0 } ?: return null
            text = text.replaceRange(at, at + new.length, old)
        }
        return JsonObject().apply { addProperty("originalFile", text) }
    }

    /**
     * Copilot asks before an edit with `rawInput: {fileName, diff}`, a git unified diff, rather than `diff` content:
     * the file now and the file with each hunk put in, as a `diff` for the card's review. Null when it doesn't apply.
     */
    private fun patchDiff(rawInput: JsonObject?): JsonObject? {
        val patch = rawInput?.str("diff") ?: return null
        val path = rawInput.str("fileName") ?: return null
        val now = readFile(path) ?: return null
        val after = applyPatch(now, patch) ?: return null
        return JsonObject().apply {
            addProperty("path", path)
            addProperty("oldText", now)
            addProperty("newText", after)
        }
    }

    /**
     * A permission request: the tool call it's about, and the options to choose from. A request to leave plan mode
     * with a plan (Codex: `kind: switch_mode`, `rawInput.plan`, "Implement this plan?") is a plan for the chat's card.
     */
    fun permission(requestId: String, params: JsonObject): AgentEvent {
        val call = params.obj("toolCall") ?: JsonObject()
        val plan = call.obj("rawInput")?.str("plan")
        if (call.str("kind") == "switch_mode" && plan != null) {
            return AgentEvent.PlanProposed(requestId, plan, null, JsonObject().apply { addProperty("plan", plan) })
        }
        val tool = call.str("toolCallId")?.let(tools::get) ?: Tool(null, null, null, null)
        call.str("kind")?.let { tool.kind = it }
        call.str("title")?.let { tool.title = it }
        call.obj("rawInput")?.let { tool.rawInput = it }
        call.arr("locations")?.let { tool.locations = it }
        val diff = diff(call) ?: patchDiff(tool.rawInput)
        val input = input(tool, diff)
        val options = params.arr("options").orEmpty()
        val name = name(tool)
        return AgentEvent.PermissionRequested(
            requestId = requestId,
            toolName = name,
            // "Allow the agent to use Edit?", as for Claude; what it edits or runs is the detail.
            displayName = name,
            detail = input.str("command") ?: input.str("file_path") ?: tool.title.orEmpty(),
            // Why the agent asked, e.g. Cursor's "Not in allowlist: echo".
            reason = contentText(call).takeIf { it.isNotBlank() },
            input = input,
            alwaysOptions = options.filter { it.str("kind") == "allow_always" }.map { option ->
                AlwaysAllowOption(option.str("name") ?: "Allow always", "Remembered by the agent", option)
            },
            reviewable = diff != null,
        )
    }

    /** The turn ended with ACP [stopReason]; [durationMs] measured by the session. */
    fun turnEnded(stopReason: String?, durationMs: Long): AgentEvent.TurnEnded {
        textId = null
        return when (stopReason) {
            "end_turn", null -> AgentEvent.TurnEnded(failed = false, durationMs = durationMs, contextWindow = contextWindow)
            "max_turn_requests" -> AgentEvent.TurnEnded(failed = false, turnLimit = true, durationMs = durationMs, contextWindow = contextWindow)
            "cancelled" -> AgentEvent.TurnEnded(failed = true, subtype = stopReason, durationMs = durationMs, contextWindow = contextWindow)
            else -> AgentEvent.TurnEnded(
                failed = true,
                message = when (stopReason) {
                    "max_tokens" -> "The reply reached the agent's output limit."
                    "refusal" -> "The agent declined to continue."
                    else -> "Turn ended: $stopReason"
                },
                subtype = stopReason,
                durationMs = durationMs,
                contextWindow = contextWindow,
            )
        }
    }

    fun turnFailed(message: String): AgentEvent.TurnEnded {
        textId = null
        return AgentEvent.TurnEnded(failed = true, message = message, contextWindow = contextWindow)
    }

    private fun onPlan(entries: JsonArray, out: MutableList<AgentEvent>) {
        val next = entries.mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject }.mapIndexed { index, entry ->
            val status = when (entry.str("status")) {
                "in_progress" -> TaskStatus.InProgress
                "completed" -> TaskStatus.Completed
                else -> TaskStatus.Pending
            }
            Triple("plan-$index", entry.str("content").orEmpty(), status)
        }
        next.forEachIndexed { index, (id, subject, status) ->
            if (index >= todos.size) out += AgentEvent.TodoAdded(id, subject, null)
            out += AgentEvent.TodoUpdated(id, subject, null, status)
        }
        (next.size until todos.size).forEach { out += AgentEvent.TodoRemoved(todos[it].first) }
        todos = next.map { it.first to it.third }
    }

    companion object {
        /**
         * The models in a `session/new` (or load) result. Antigravity's `configOptions` list models and the thinking
         * level ([effortOption]) separately, so each model offers those levels; Cursor's `models` carry any effort in
         * the id itself.
         */
        fun models(session: JsonObject, effortOption: String?): AgentEvent.ModelsReported? {
            val options = session.arr("configOptions").orEmpty()
            val effort = effortOption?.let { id -> options.firstOrNull { it.str("id") == id } }
            val levels = effort?.arr("options").orEmpty().mapNotNull { it.str("value") }
            options.firstOrNull { it.str("category") == "model" }?.let { model ->
                val list = model.arr("options").orEmpty().mapNotNull { option ->
                    val value = option.str("value") ?: return@mapNotNull null
                    ModelOption(value, option.str("name") ?: value, option.str("description").orEmpty(), null, levels)
                }
                if (list.isNotEmpty()) return AgentEvent.ModelsReported(list, model.str("currentValue"), effort?.str("currentValue"))
            }
            val models = session.obj("models") ?: return null
            val list = models.arr("availableModels").orEmpty().mapNotNull { model ->
                val id = model.str("modelId") ?: return@mapNotNull null
                ModelOption(id, model.str("name") ?: id, model.str("description").orEmpty(), null)
            }
            return list.takeIf { it.isNotEmpty() }?.let { AgentEvent.ModelsReported(it, models.str("currentModelId"), null) }
        }

        /** The chat's tool name for an ACP tool kind. */
        fun name(kind: String?, title: String?): String = when (kind) {
            "edit" -> "Edit"
            "delete" -> "Delete"
            "move" -> "Move"
            "read" -> "Read"
            "search" -> "Grep"
            "execute" -> "Bash"
            "fetch" -> "WebFetch"
            "think" -> "Think"
            else -> title?.takeIf { it.isNotBlank() && it.length <= 40 } ?: "Tool"
        }

        private fun name(tool: Tool) = name(tool.kind, tool.rawInput?.str("_toolName") ?: tool.title)

        /** The first `diff` content of a tool call. */
        private fun diff(call: JsonObject): JsonObject? = diffs(call).firstOrNull()

        private fun diffs(call: JsonObject): List<JsonObject> = call.arr("content").orEmpty().filter { it.str("type") == "diff" }

        /**
         * The agent's raw input plus the fields the chat reads: `command` for commands (Antigravity calls it
         * `CommandLine`), `file_path` from the first location or diff, and for edits Claude's Edit fields, so the
         * change can be reviewed before it's allowed.
         */
        private fun input(tool: Tool, diff: JsonObject?): JsonObject {
            val input = tool.rawInput?.deepCopy() ?: JsonObject()
            if (tool.kind == "execute" && input.str("command") == null) {
                (input.str("CommandLine") ?: input.get("command")?.takeIf { it.isJsonArray }?.asJsonArray?.joinToString(" ") { it.asString } ?: tool.title)
                    ?.let { input.addProperty("command", it) }
            }
            val path = diff?.str("path")
                ?: tool.locations.orEmpty().firstOrNull()?.str("path")
                ?: input.str("path") ?: input.str("Path")
            if (path != null && input.str("file_path") == null) input.addProperty("file_path", path)
            if (diff != null) {
                input.addProperty("old_string", diff.str("oldText").orEmpty())
                input.addProperty("new_string", diff.str("newText").orEmpty())
            }
            return input
        }

        private fun contentText(call: JsonObject): String = call.arr("content").orEmpty()
            .filter { it.str("type") == "content" }
            .mapNotNull { it.obj("content")?.takeIf { c -> c.str("type") == "text" }?.str("text") }
            .joinToString("\n")

        /** A finished tool call's output: its text content, or Cursor's `{exitCode, stdout, stderr}`. */
        private fun resultText(update: JsonObject): String {
            contentText(update).takeIf { it.isNotBlank() }?.let { return it }
            val raw = update.get("rawOutput") ?: return ""
            if (raw.isJsonPrimitive) return raw.asString
            val output = raw.takeIf { it.isJsonObject }?.asJsonObject ?: return ""
            output.str("output")?.let { return it }
            return listOfNotNull(output.str("stdout"), output.str("stderr")).filter { it.isNotBlank() }.joinToString("\n")
        }

        private fun JsonArray?.orEmpty(): List<JsonObject> =
            this?.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject }.orEmpty()

        internal fun JsonObject.str(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
        internal fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject

        /** [key]'s array; null when it's missing or not an array (`content` is an object in message chunks). */
        internal fun JsonObject.arr(key: String): JsonArray? = get(key)?.takeIf { it.isJsonArray }?.asJsonArray
        private fun JsonObject.long(key: String): Long? = get(key)?.takeIf { it.isJsonPrimitive }?.asLong

        /**
         * [text] with a unified diff's hunks put in, each found by its context and removed lines; null when one isn't
         * there, or the diff has no hunks.
         */
        internal fun applyPatch(text: String, patch: String): String? {
            val hunks = mutableListOf<Pair<MutableList<String>, MutableList<String>>>()
            val lines = patch.trimEnd('\n').lines()
            for (line in lines) {
                when {
                    line.startsWith("@@") -> hunks += mutableListOf<String>() to mutableListOf()
                    // One file's diff: a second file's header ends it.
                    line.startsWith("diff --git") && hunks.isNotEmpty() -> break
                    hunks.isEmpty() || line.startsWith("\\") -> Unit
                    // An empty context line, when the diff dropped its leading space.
                    line.isEmpty() -> { hunks.last().first += ""; hunks.last().second += "" }
                    line.startsWith("-") -> hunks.last().first += line.substring(1)
                    line.startsWith("+") -> hunks.last().second += line.substring(1)
                    line.startsWith(" ") -> line.substring(1).let { hunks.last().first += it; hunks.last().second += it }
                }
            }
            if (hunks.isEmpty()) return null
            var result = text
            var from = 0
            for ((old, new) in hunks) {
                val before = old.joinToString("\n")
                val after = new.joinToString("\n")
                val at = if (before.isEmpty()) from else result.indexOf(before, from).takeIf { it >= 0 } ?: return null
                result = result.replaceRange(at, at + before.length, after)
                from = at + after.length
            }
            return result
        }

        private val SHELL_EXIT = Regex("""\s*<shellId: \S+ completed with exit code (-?\d+)>\s*$""")
    }
}

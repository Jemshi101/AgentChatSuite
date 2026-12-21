package `in`.bleuphoenix.agentchat.ui

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AlwaysAllowOption
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import `in`.bleuphoenix.agentchat.agent.SlashCommand
import `in`.bleuphoenix.agentchat.agent.TaskStatus
import `in`.bleuphoenix.agentchat.cli.CliCatalog
import `in`.bleuphoenix.agentchat.cli.ClaudeEventTranslator
import `in`.bleuphoenix.agentchat.review.ReviewState

/**
 * Applies [AgentEvent]s to [ChatState]. Call on the EDT.
 *
 * [onTurnEnd] runs when a turn finishes; [onToolSucceeded] runs for each successful tool call with the agent's own
 * result details (Claude's `tool_use_result`, which for edits includes the file's text before the change), so the
 * caller can refresh and track files the tool changed.
 */
class ChatEventReducer(
    private val state: ChatState,
    private val onToolSucceeded: (ToolItem, JsonObject?) -> Unit = { _, _ -> },
    private val onTurnEnd: (ranShellCommand: Boolean) -> Unit = {},
    /** A plan is waiting for the user's decision; the caller opens it in an editor tab. */
    private val onPlanReady: (PlanItem) -> Unit = {},
    /** The agent reported its slash commands (they change as skills and plugins load). */
    private val onCommands: (List<SlashCommand>) -> Unit = {},
    /** The agent marked one of its tasks completed; the caller ticks the plan's matching to-do. */
    private val onTaskCompleted: (subject: String) -> Unit = {},
    /** The agent finished its turn or needs the user; the caller may notify them (see [ChatNotifier]). */
    private val onAlert: (ChatAlert) -> Unit = {},
    /** The project folder: tool cards show paths in it relative to it, as the project tree does. */
    private val projectDir: String? = null,
) {

    // Until each agent has its own session class, Claude's stream-json arrives here (see [handle]).
    private val claude = ClaudeEventTranslator()

    // A turn runs from the user's message to its end. Events arriving outside a turn
    // (e.g. an interrupted tool's result) must not make the chat look busy again.
    private var turnActive = false
    private var stopRequested = false
    private var ranShellCommand = false

    /** The last conversation message the agent reported: where a new message would fork from. */
    var lastMessageUuid: String? = null
        private set

    /** Continues after a replayed transcript whose last message was [uuid]. */
    fun continueAfter(uuid: String?) {
        lastMessageUuid = uuid
    }

    private val streamedBlocks = HashMap<String, StreamedText>() // text block id
    private val toolItems = HashMap<String, ToolItem>() // tool call id

    private class StreamedText(val item: AssistantTextItem) {
        val text = StringBuilder()
    }

    fun addUserMessage(text: String, attachments: List<Attachment> = emptyList()) {
        // Finished background work has been seen by now; what's still running stays.
        state.background.removeAll { it.status != BackgroundStatus.Running }
        turnActive = true
        stopRequested = false
        state.items += UserItem(state.newKey(), text, attachments, forkPoint = lastMessageUuid)
        busy("Starting…")
    }

    /**
     * A message sent while the agent works: shown now, read by the agent at its next step (after a tool result)
     * within the turn. If the turn ends before another tool result, the CLI runs it as a turn of its own, so the chat
     * stays busy for that one (see [onTurnEnded]).
     */
    fun addMessageWhileWorking(text: String, attachments: List<Attachment> = emptyList()) {
        state.items += UserItem(state.newKey(), text, attachments, forkPoint = lastMessageUuid, sentWhileWorking = true)
        unreadMessages = true
    }

    // A message sent while the agent works, not yet read: no tool result has come since.
    private var unreadMessages = false

    fun requestStop() {
        stopRequested = true
        busy("Stopping…")
    }

    fun addNotice(text: String, isError: Boolean) {
        state.items += NoticeItem(state.newKey(), text, isError)
    }

    /** Ends the turn without a [AgentEvent.TurnEnded], e.g. when the CLI process exits or a request fails. */
    fun endTurn() {
        // The streamed text is final now; keeping a second copy of every reply would double a long chat's memory.
        flush()
        streamedBlocks.clear()
        turnActive = false
        state.busy = false
        state.status = ""
    }

    /** Streamed text accumulates here and is copied into the state by [flush], so markdown isn't re-parsed per token. */
    fun flush() {
        streamedBlocks.values.forEach { block ->
            if (block.item.text.length != block.text.length) block.item.text = block.text.toString()
        }
    }

    /** A Claude CLI stream-json event or transcript entry (see docs/PROTOCOL.md). */
    fun handle(event: JsonObject) {
        claude.translate(event).forEach(::apply)
    }

    fun apply(event: AgentEvent) {
        when (event) {
            AgentEvent.SessionStarted -> onSessionStarted()
            AgentEvent.ConversationReset -> onConversationReset()
            is AgentEvent.ForkPoint -> lastMessageUuid = event.id
            is AgentEvent.MessageCursor -> state.items.lastOrNull { it is UserItem }?.let { (it as UserItem).forkPoint = event.id }
            // Names the tab, which is the panel's (ChatPanel.agentTitle).
            is AgentEvent.TitleReported -> Unit
            is AgentEvent.ModeReported -> state.mode = PermissionMode.reported(state.mode, event.mode)
            is AgentEvent.ModelReported -> onModel(event.model)
            is AgentEvent.ModelsReported -> {
                state.models = event.models
                event.current?.let { state.model = it }
                event.effort?.let { state.effort = it }
            }
            is AgentEvent.McpServersReported -> state.mcpServers = event.servers
            is AgentEvent.CommandsChanged -> {
                state.commands = event.commands
                onCommands(event.commands)
            }
            is AgentEvent.Status -> busy(event.label)
            is AgentEvent.Notice -> addNotice(event.text, event.isError)
            is AgentEvent.ContextUsed -> state.context = ContextUsage(event.tokens, state.context?.window)
            is AgentEvent.Compacted -> onCompacted(event)
            is AgentEvent.TextStarted -> {
                val item = AssistantTextItem(state.newKey())
                streamedBlocks[event.id] = StreamedText(item)
                state.items += item
                busy("Writing…")
            }
            is AgentEvent.TextDelta -> streamedBlocks[event.id]?.text?.append(event.text)
            is AgentEvent.Text -> state.items += AssistantTextItem(state.newKey(), event.text)
            is AgentEvent.UserMessage -> {
                flush()
                state.items += UserItem(state.newKey(), event.text, emptyList(), forkPoint = null)
            }
            is AgentEvent.ReplyFailed -> onReplyFailed(event)
            is AgentEvent.ToolStarted -> onToolStarted(event)
            is AgentEvent.ToolFinished -> onToolFinished(event)
            is AgentEvent.SubagentProgress -> onSubagentProgress(event)
            is AgentEvent.TodoAdded -> if (state.tasks.none { it.id == event.id }) {
                state.tasks += TaskEntry(event.id, event.subject, event.activeForm)
            }
            is AgentEvent.TodoUpdated -> onTodoUpdated(event)
            is AgentEvent.TodoRemoved -> state.tasks.removeAll { it.id == event.id }
            is AgentEvent.BackgroundStarted -> if (state.background.none { it.id == event.id }) {
                state.background += BackgroundTask(event.id, event.type, event.description)
            }
            is AgentEvent.BackgroundActivity -> state.background.firstOrNull { it.id == event.id }?.activity = event.description
            is AgentEvent.BackgroundFinished -> onBackgroundFinished(event)
            is AgentEvent.BackgroundRunning -> onBackgroundRunning(event)
            is AgentEvent.PermissionRequested -> onPermissionRequested(event)
            is AgentEvent.PlanProposed -> onPlanProposed(event)
            is AgentEvent.TurnStarted -> {
                turnActive = true
                stopRequested = false
                busy(event.status)
            }
            is AgentEvent.TurnEnded -> onTurnEnded(event)
        }
    }

    private fun onSessionStarted() {
        // A background task finished while the agent was idle: the CLI starts a turn of its own so the agent can
        // react to it.
        if (!turnActive && followUpExpected) {
            followUpExpected = false
            turnActive = true
            stopRequested = false
            busy("Looking at the finished background task…")
        }
    }

    /** `/clear` started a new session with empty context: the view starts over too. */
    private fun onConversationReset() {
        flush()
        state.items.clear()
        state.tasks.clear()
        state.context = null
        streamedBlocks.clear()
        toolItems.clear()
        lastMessageUuid = null
        addNotice("Started a new conversation. The previous one is in chat history.", isError = false)
    }

    private fun busy(label: String) {
        if (!turnActive) return
        state.busy = true
        state.status = label
    }

    private fun onCompacted(event: AgentEvent.Compacted) {
        flush()
        val before = event.before ?: state.context?.used ?: 0L
        state.items += CompactedItem(state.newKey(), event.automatic, before, event.after)
        event.after?.let { state.context = ContextUsage(it, state.context?.window) }
        state.longChatHintDismissed = false
    }

    /** The model each message runs on; follows a `/model` typed in the chat too. */
    private fun onModel(id: String) {
        val chosen = state.models.firstOrNull { it.value == (state.model ?: CliCatalog.DEFAULT) }
        if (chosen?.resolvedModel == id || chosen?.value == id) return
        CliCatalog.optionFor(state.models, id)?.let { state.model = it.value }
    }

    /** Not being signed in gets a card that signs in; anything else shows as an error. */
    private fun onReplyFailed(event: AgentEvent.ReplyFailed) {
        flush()
        shownError = event.text
        if (event.authRequired) {
            state.items += LoginItem(state.newKey(), retry = state.items.lastOrNull { it is UserItem } as UserItem?, text = state.signIn)
        } else {
            addNotice(event.text.ifEmpty { event.code }, isError = true)
        }
    }

    // The error a made-up reply already showed this turn, so the turn's end doesn't show it again.
    private var shownError: String? = null

    private fun onToolStarted(event: AgentEvent.ToolStarted) {
        flush()
        val item = ToolItem(
            key = state.newKey(),
            name = event.name,
            summary = projectRelative(event.name, event.summary, projectDir),
            inputJson = PRETTY.toJson(event.input),
            input = event.input,
            filePath = event.filePath,
            diffable = event.diffable,
            label = if (event.isShell || event.name in COMMAND_TOOLS) {
                CommandLabel.of(event.input, event.input?.get("command")?.takeIf { it.isJsonPrimitive }?.asString ?: event.summary)
            } else {
                null
            },
        )
        event.id?.let { toolItems[it] = item }
        if (event.isAgent) item.agent = AgentProgress(type = event.agentType)
        if (event.isShell) ranShellCommand = true
        state.items += item
        busy("Running ${event.name}…")
    }

    private fun onToolFinished(event: AgentEvent.ToolFinished) {
        // The agent's next step, which reads any message sent while it worked.
        unreadMessages = false
        val item = toolItems[event.id] ?: return
        event.filePath?.let { item.filePath = it }
        item.result = event.text.ifEmpty { "(no output)" }
        item.endedAt = System.currentTimeMillis()
        event.backgroundTaskId?.let { id ->
            item.background = true
            event.outputFile?.let { file -> state.background.firstOrNull { it.id == id }?.outputFile = file }
        }
        item.status = if (event.isError) ToolStatus.Failed else ToolStatus.Succeeded
        item.agent = item.agent?.copy(done = true)
        if (!event.isError) onToolSucceeded(item, event.raw)
    }

    private fun onTodoUpdated(event: AgentEvent.TodoUpdated) {
        val task = state.tasks.firstOrNull { it.id == event.id } ?: return
        event.subject?.let { task.subject = it }
        event.activeForm?.let { task.activeForm = it }
        when (event.status) {
            TaskStatus.Completed -> if (task.status != TaskStatus.Completed) {
                task.status = TaskStatus.Completed
                onTaskCompleted(task.subject)
            }
            null -> Unit
            else -> task.status = event.status
        }
    }

    /** Only sub-agent calls show progress on their card; background commands report through the same events. */
    private fun onSubagentProgress(event: AgentEvent.SubagentProgress) {
        val item = toolItems[event.toolId] ?: return
        val progress = item.agent ?: return
        item.agent = progress.copy(
            activity = event.activity ?: progress.activity,
            toolUses = event.toolUses ?: progress.toolUses,
            tokens = event.tokens ?: progress.tokens,
            done = progress.done || event.done,
        )
    }

    // A background task finished outside a turn, so the agent's next session start begins a turn of its own.
    private var followUpExpected = false

    private fun onBackgroundFinished(event: AgentEvent.BackgroundFinished) {
        val task = state.background.firstOrNull { it.id == event.id } ?: return
        event.outputFile?.let { task.outputFile = it }
        task.finish(event.status)
        if (!event.announce) return
        val verb = when (task.status) {
            BackgroundStatus.Stopped -> "stopped"
            BackgroundStatus.Failed -> "failed"
            else -> "finished"
        }
        addNotice("Background ${if (task.isShell) "command" else "task"} $verb: ${task.description}", isError = task.status == BackgroundStatus.Failed)
        if (!turnActive && task.status != BackgroundStatus.Stopped) followUpExpected = true
    }

    /** Adds any running task missed, and finishes the ones gone from the list. */
    private fun onBackgroundRunning(event: AgentEvent.BackgroundRunning) {
        event.tasks.forEach(::apply)
        val ids = event.tasks.map { it.id }.toSet()
        state.background.filter { it.status == BackgroundStatus.Running && it.id !in ids }.forEach { it.finish("completed") }
    }

    private fun BackgroundTask.finish(status: String) {
        if (this.status != BackgroundStatus.Running) return
        this.status = when (status) {
            "killed", "stopped" -> BackgroundStatus.Stopped
            "failed", "error" -> BackgroundStatus.Failed
            else -> BackgroundStatus.Completed
        }
        endedAt = System.currentTimeMillis()
    }

    private fun onPermissionRequested(event: AgentEvent.PermissionRequested) {
        val item = PermissionItem(
            key = state.newKey(),
            requestId = event.requestId,
            toolName = event.toolName,
            title = "Allow the agent to use ${event.displayName}?",
            detail = event.detail,
            reason = event.reason,
            input = event.input,
            alwaysOptions = event.alwaysOptions,
            reviewable = event.reviewable,
        )
        state.items += item
        busy("Waiting for your approval")
        onAlert(ChatAlert.permission(item))
    }

    private fun onPlanProposed(event: AgentEvent.PlanProposed) {
        flush()
        state.items.filterIsInstance<PlanItem>().forEach { it.superseded = true }
        val item = PlanItem(
            key = state.newKey(),
            requestId = event.requestId,
            title = planTitle(event.plan),
            planText = event.plan,
            planFilePath = event.planFilePath,
            input = event.input,
        )
        state.items += item
        busy("Plan ready for review")
        onPlanReady(item)
        onAlert(ChatAlert.plan(item))
    }

    /** Records the user's decision on a plan; the caller sends it to the agent. */
    fun answeredPlan(item: PlanItem, outcome: String, building: Boolean) {
        item.outcome = outcome
        busy(if (building) "Building…" else "Waiting for your feedback")
    }

    /** Records the user's answer on [item]; the caller sends it to the agent. */
    fun answered(item: PermissionItem, allowed: Boolean, always: AlwaysAllowOption?) {
        item.outcome = when {
            always != null -> "Allowed · ${always.label}"
            allowed -> "Allowed"
            else -> "Denied"
        }
        busy(if (allowed) "Running ${item.toolName}…" else "Thinking…")
    }

    /** Adds a card listing the files the agent changed in the turn that just ended. */
    fun addChanges(paths: List<String>, review: ReviewState) {
        state.items += ChangesItem(state.newKey(), paths, review)
    }

    private fun onTurnEnded(event: AgentEvent.TurnEnded) {
        flush()
        endTurn()

        val failed = event.failed
        if (event.turnLimit) {
            addNotice(
                "The agent stopped after ${event.turns?.let { "$it steps" } ?: "the most steps allowed"}, the turn limit in Settings. " +
                    "Send a message, such as \"continue\", to let it go on.",
                isError = false,
            )
        }
        val alert = when {
            failed && !stopRequested -> ChatAlert.failed(event.message ?: shownError ?: "Turn ended: ${event.subtype}")
            // A message sent during the turn that the agent didn't reach runs next: the work isn't finished.
            failed || unreadMessages -> null
            else -> ChatAlert.finished(
                state.items.lastOrNull { it is AssistantTextItem || it is UserItem }?.let { (it as? AssistantTextItem)?.text },
                event.durationMs?.let { it / 1000.0 },
            )
        }
        when {
            // An interrupted turn ends as failed.
            failed && stopRequested -> addNotice("Stopped.", isError = false)
            failed && shownError != null && event.message in listOf(null, shownError) -> Unit
            failed -> addNotice(event.message ?: "Turn ended: ${event.subtype}", isError = true)
        }
        stopRequested = false
        shownError = null

        val shell = ranShellCommand
        ranShellCommand = false
        // A message sent while the agent worked that it didn't reach runs as the next turn: stay busy for it, before
        // the caller's turn-end handling (which would send the next queued message).
        if (unreadMessages && !failed) {
            unreadMessages = false
            turnActive = true
            busy("Reading your message…")
        }
        // Before the turn's timing line, so a changes card added by the caller sits above it.
        onTurnEnd(shell)
        alert?.let(onAlert)

        val parts = mutableListOf<String>()
        (event.durationMs ?: event.apiDurationMs)?.let { parts += "%.1fs".format(it / 1000.0) }
        event.costUsd?.let { parts += "$%.4f".format(it) }
        if (parts.isNotEmpty()) state.items += TurnMetaItem(state.newKey(), parts.joinToString(" · "))

        event.contextWindow?.let { state.context = ContextUsage(state.context?.used ?: 0, it) }
    }

    internal companion object {
        val PRETTY = GsonBuilder().setPrettyPrinting().create()

        /** Commands are shown as the agent wrote them; a `cd` into the project means something there. */
        private val COMMAND_TOOLS = setOf("Bash", "PowerShell")

        /**
         * A tool card's [summary] with paths in [projectDir] shown relative to it (`src/Main.kt`, not the whole path
         * the agent sent): Claude's file tools and Antigravity's titles name files by their full path.
         */
        fun projectRelative(tool: String, summary: String, projectDir: String?): String {
            if (projectDir.isNullOrEmpty() || tool in COMMAND_TOOLS) return summary
            // On Windows the IDE writes C:/Users/… and the agent C:\Users\… (or c:\users\…): match either way.
            val base = projectDir.trimEnd('/', '\\').split('/', '\\').joinToString("""[/\\]""") { Regex.escape(it) }
            return Regex("""$base[/\\]""", RegexOption.IGNORE_CASE).replace(summary, "")
        }

        /** The plan's first heading, or its first line. */
        fun planTitle(plan: String): String {
            val lines = plan.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val heading = lines.firstOrNull { it.startsWith("#") }?.trimStart('#')?.trim()
            return (heading ?: lines.firstOrNull() ?: "Plan").replace("`", "").take(120)
        }
    }
}

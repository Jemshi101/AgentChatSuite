package `in`.bleuphoenix.agentchat.ui

import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.SequentialTaskExecutor
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AgentSession
import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.CliLogin
import `in`.bleuphoenix.agentchat.agent.SignInRequired
import `in`.bleuphoenix.agentchat.agent.AlwaysAllowOption
import `in`.bleuphoenix.agentchat.agent.McpStatus
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import `in`.bleuphoenix.agentchat.agent.SessionInfo
import `in`.bleuphoenix.agentchat.agent.SlashCommand
import `in`.bleuphoenix.agentchat.backends.AgentBackends
import `in`.bleuphoenix.agentchat.backends.AgentInstaller
import `in`.bleuphoenix.agentchat.cli.ClaudeBackend
import `in`.bleuphoenix.agentchat.cli.TestCommands
import `in`.bleuphoenix.agentchat.cli.PowerShellReadOnly
import `in`.bleuphoenix.agentchat.edit.InlineEditRunner
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressIndicator
import `in`.bleuphoenix.agentchat.cli.CliCatalog
import `in`.bleuphoenix.agentchat.cli.InstructionFiles
import `in`.bleuphoenix.agentchat.cli.ReadOnlyCommands
import `in`.bleuphoenix.agentchat.history.ChatHistory
import `in`.bleuphoenix.agentchat.history.TranscriptReplay
import `in`.bleuphoenix.agentchat.ide.FileMatch
import `in`.bleuphoenix.agentchat.ide.IdeBridge
import `in`.bleuphoenix.agentchat.edit.ApplyCode
import `in`.bleuphoenix.agentchat.ui.compose.MarkdownSegment
import `in`.bleuphoenix.agentchat.ide.KeymapBridge
import `in`.bleuphoenix.agentchat.plan.PlanFiles
import `in`.bleuphoenix.agentchat.plan.PlanService
import `in`.bleuphoenix.agentchat.review.Checkpoints
import `in`.bleuphoenix.agentchat.review.FileReview
import `in`.bleuphoenix.agentchat.review.GitDeletions
import `in`.bleuphoenix.agentchat.review.ReviewService
import `in`.bleuphoenix.agentchat.settings.AgentChatSettings
import `in`.bleuphoenix.agentchat.ui.compose.ChatActions
import `in`.bleuphoenix.agentchat.ui.compose.ChatScreen
import `in`.bleuphoenix.agentchat.ui.compose.ProvideModernMarkdown
import `in`.bleuphoenix.agentchat.ui.compose.ProvideChatFontScale
import `in`.bleuphoenix.agentchat.ui.compose.ChatAppearance
import `in`.bleuphoenix.agentchat.ui.compose.TaskLists
import `in`.bleuphoenix.agentchat.ui.compose.filesLabel
import org.jetbrains.annotations.VisibleForTesting
import com.intellij.openapi.options.ShowSettingsUtil
import `in`.bleuphoenix.agentchat.settings.McpServersConfigurable
import `in`.bleuphoenix.agentchat.settings.AgentChatConfigurable
import `in`.bleuphoenix.agentchat.voice.VoiceController
import org.jetbrains.jewel.bridge.JewelComposePanel
import org.jetbrains.jewel.intui.markdown.bridge.ProvideMarkdownStyling
import java.awt.datatransfer.Transferable
import java.io.File
import java.util.UUID
import javax.swing.JComponent
import javax.swing.Timer

/**
 * One chat tab: connects the [AgentSession], the [ChatState] and the Compose [ChatScreen]. [onTitle] names the tab;
 * [openInNewChat] continues a past chat in another tab when this one is already in use.
 */
class ChatPanel(
    private val project: Project,
    private val onTitle: (String) -> Unit = {},
    /** Whether the user can see this chat now (its tab selected, the tool window open, the IDE focused). */
    private val isWatched: () -> Boolean = { true },
    /** The chat's name, as its tab shows it. */
    private val chatTitle: () -> String = { "" },
    /** Brings this chat forward: the IDE, the tool window and its tab. */
    private val bringForward: () -> Unit = {},
    private val openInNewChat: (SessionInfo) -> Unit = {},
    /** The agent to run (an `AgentBackend` id), e.g. a past chat's; null for Settings' choice for new chats. */
    agentId: String? = null,
) : Disposable, ChatActions {

    @Volatile
    private var disposed = false

    @VisibleForTesting
    internal val state = ChatState()
    private val workDir = project.basePath ?: System.getProperty("user.home")

    // CLI requests run one at a time, in order (see [toCli]).
    private val cliRequests = SequentialTaskExecutor.createSequentialApplicationPoolExecutor("Agent CLI requests")
    private val ide = IdeBridge(project)
    private val plans = PlanService.getInstance(project)
    private val reviews = ReviewService.getInstance(project)
    private val context = ChatContext(project, state, this)

    // Files Claude changed in the current turn, for the "Files changed" card when it ends.
    private val turnEditedPaths = linkedSetOf<String>()

    // Committed files already deleted when the turn started (null outside git), so the turn's own deletions stand out.
    private var deletedBeforeTurn: Future<Set<String>?>? = null

    // File contents before each message's changes, for "Restore checkpoint"; the message being answered now.
    private val checkpoints = Checkpoints()
    private var currentTurn: UserItem? = null

    // Things Claude should know with the next message (e.g. files restored to a checkpoint).
    private val notesForAgent = mutableListOf<String>()

    /** Debug mode's log file for code that runs on this computer, one per chat; Claude deletes it once it's fixed. */
    private val debugLogFile = File(workDir, ".claude/debug-${UUID.randomUUID().toString().take(6)}.log").path

    /** Whether Claude has been told how Debug mode works since the chat last switched to it. */
    private var debugExplained = false

    /** The name the user gave the chat ([rename]); the first message no longer names it. */
    private var customTitle: String? = null

    private val titles = ChatTitles.getInstance(project)
    private val allowRules = AllowRules.getInstance(project)

    /** The chat's first message, until the chat has a proper name ([named]); see [nameChat]. */
    private var firstMessage: String? = null

    /** Whether the chat has a name better than its first message: the agent's, or one asked of it. */
    private var named = false

    /** Whether a name has been asked of the agent already ([nameChat]), so it's asked once. */
    private var nameRequested = false

    /** A name not saved to the history yet (no session or transcript before the first message); see [saveTitle]. */
    private var unsavedTitle: String? = null

    // Plans this chat registered with [plans]; removed when decided or when the chat closes.
    private val pendingPlanPaths = mutableSetOf<String>()

    // The readable copy of each plan, by the CLI's plan file; revisions of a plan reuse its copy.
    // The chat's plan file (see planFile) and the plans already written to it.
    private var chatPlanFile: File? = null
    private val writtenPlanRequests = HashSet<String>()

    private val reducer: ChatEventReducer = ChatEventReducer(
        state,
        onToolSucceeded = { item, result -> if (item.name in FILE_EDITING_TOOLS) item.filePath?.let { fileEdited(it, result) } },
        onTurnEnd = { ranShellCommand ->
            if (ranShellCommand) ide.refreshProject()
            saveTitle()
            nameChat()
            devSteps.removeFirstOrNull()?.let(::runDevStep)
            // Files the turn deleted (rm, the agent's own delete tool) are listed as deleted, and committed ones it
            // deleted without editing are put up for review; then the turn's "Files changed" card.
            val edited = turnEditedPaths.toList()
            turnEditedPaths.clear()
            reviews.checkDeleted()
            reviewDeletions(currentTurn) { deleted ->
                val changed = (edited + deleted).distinct()
                if (changed.isNotEmpty()) {
                    reducer.addChanges(changed, reviews.state)
                    reviews.openTab(focus = false)
                }
                // After the turn's last items are added.
                ApplicationManager.getApplication().invokeLater(::sendNextQueued, ModalityState.nonModal()) { disposed }
            }
        },
        // Like Cursor, a finished plan opens in an editor tab right away.
        onPlanReady = { openPlan(it) },
        onCommands = { CliCatalog.updateCommands(workDir, it) },
        onTaskCompleted = ::tickPlanTodo,
        onAlert = { notifier.alert(it) },
        projectDir = workDir,
    )

    private val notifier = ChatNotifier(
        project,
        chatTitle = chatTitle,
        watching = isWatched,
        queued = { state.queued.isNotEmpty() },
        show = { itemKey ->
            bringForward()
            itemKey?.let { state.scrollTo = it }
        },
    )

    /**
     * The agent this chat runs: a past chat's, else `-Pagent=` with runIde, else Settings → New Chats → Agent. It can
     * be changed from the chat's agent picker until the first message ([selectAgent]).
     */
    private var backend: AgentBackend = AgentBackends.byId(agentId ?: System.getProperty(DEV_AGENT) ?: AgentChatSettings.options.agent)

    // Claude's catalog, model and effort settings are Claude's; other agents report their own (ModelsReported).
    private val isClaude get() = backend === ClaudeBackend

    private var session: AgentSession = newSession()

    /** A session of [backend]; its events are dropped once the chat has switched to another agent's session. */
    private fun newSession(): AgentSession {
        lateinit var created: AgentSession
        created = backend.newSession(workDir, object : AgentSession.Listener {
            override fun onEvents(events: List<AgentEvent>) = onEdt {
                if (session !== created) return@onEdt
                events.forEach { event ->
                    if (event is AgentEvent.TitleReported) agentTitle(event.title)
                    val answered = event is AgentEvent.PermissionRequested &&
                        (approveReadOnly(event) || declineInAskMode(event) || approveTestsAndRules(event))
                    if (!answered) reducer.apply(if (event is AgentEvent.PermissionRequested) withAlwaysAllow(event) else event)
                }
            }

            override fun onExit(exitCode: Int, stderr: String) = onEdt {
                if (session !== created) return@onEdt
                reducer.endTurn()
                if (exitCode != 0) {
                    val details = stderr.trim().takeIf { it.isNotEmpty() }?.let { ":\n$it" }.orEmpty()
                    reducer.addNotice("The agent exited with code $exitCode$details", isError = true)
                }
                sendNextQueued()
            }
        })
        return created
    }

    // Streamed text is copied into the UI state a few times per frame-ish, not per token.
    private val flushTimer = Timer(STREAM_FLUSH_MS) { reducer.flush() }

    val component: JComponent = JewelComposePanel(focusOnClickInside = true) {
        ProvideChatFontScale {
            ProvideMarkdownStyling(project) {
                ProvideModernMarkdown { ChatScreen(state, this) }
            }
        }
    }.withSwingSizes()

    val preferredFocusComponent: JComponent get() = component

    init {
        Disposer.register(this, session)
        KeymapBridge.install(component, this)
        state.review = reviews.state
        state.agents = AgentBackends.ALL.map { it.id to it.displayName }
        state.installCommands = AgentBackends.ALL.mapNotNull { agent -> AgentInstaller.command(agent)?.let { agent.id to it } }.toMap()
        // No agent chosen yet (a first chat): use the first one installed, so the chat works with what the user has.
        val chosen = agentId != null || System.getProperty(DEV_AGENT) != null || AgentChatSettings.options.agent != null
        recheckAgents(pickInstalled = !chosen)

        // Start in the configured mode; the session isn't running yet, so this only sets its launch flag.
        val defaultMode = PermissionMode.fromCli(
            AgentChatSettings.options.permissionMode ?: AgentChatSettings.DEFAULT_PERMISSION_MODE,
        )
        state.mode = defaultMode
        session.setMode(defaultMode)
        showAgent()
        ChatAppearance.fontPercent = AgentChatSettings.options.chatFontPercent
        state.shortcutTips = shortcutTips()
        background {
            val files = InstructionFiles.resolve(workDir, InstructionFiles.names(AgentChatSettings.options.instructionFiles))
            if (files.isNotEmpty()) onEdt { state.instructionsNote = "Instructions: ${files.joinToString { it.name }} (instead of CLAUDE.md)" }
        }

        flushTimer.start()
        loadRecentChats()
        state.focusRequests++
        LOG.info("Chat panel created for ${project.name}")
        ApplicationManager.getApplication().invokeLater(::sendDevAutoPrompt, ModalityState.nonModal(), project.disposed)
    }

    /**
     * Development aid: `runIde -PautoPrompt=<text>` sets [DEV_AUTO_PROMPT], and the first chat sends that text in
     * Plan mode, or in the mode given by `-PautoMode=<id>` ([DEV_AUTO_MODE]), with the files in `-PautoAttach=<paths>`
     * ([DEV_AUTO_ATTACH], separated by the path separator) attached,
     * Plan mode, so the plan flow can be exercised in the sandbox without typing. Unset in normal use.
     */
    private fun sendDevAutoPrompt() {
        val prompt = System.getProperty(DEV_AUTO_PROMPT)?.takeIf { it.isNotBlank() } ?: return
        if (!devAutoPromptSent.compareAndSet(false, true)) return
        LOG.info("Sending development auto-prompt")
        selectMode(PermissionMode.fromCli(System.getProperty(DEV_AUTO_MODE) ?: "plan"))
        System.getProperty(DEV_AUTO_ATTACH)?.split(File.pathSeparator)?.filter { it.isNotBlank() }?.map(::File)?.let(context::addFiles)
        // "type:<text>" only types it, e.g. to look at the "/" or "@" list.
        prompt.removePrefix("type:").takeIf { it != prompt }?.let {
            suggest(it)
            return
        }
        val sendPrompt = {
            suggest(prompt)
            send()
        }
        // -PautoResume: continue the project's most recent chat first.
        if (System.getProperty(DEV_AUTO_RESUME) != null) {
            background {
                val latest = project.basePath?.let(ChatHistory::list)?.firstOrNull()
                onEdt { if (latest != null) load(latest, then = sendPrompt) else sendPrompt() }
            }
        } else {
            sendPrompt()
        }
    }

    // -PautoSteps: further development messages, one per finished turn.
    private val devSteps: MutableList<String> = System.getProperty(DEV_AUTO_STEPS)?.split("||")?.map { it.trim() }?.toMutableList()
        ?: mutableListOf()

    /**
     * A development step: "edit:<text>" edits the last message to <text>; "model:<value>" picks a model and sends the
     * next step; anything else is sent as a message.
     */
    private fun runDevStep(step: String): Unit = ApplicationManager.getApplication().invokeLater({
        LOG.info("Development step: $step")
        step.removePrefix("model:").takeIf { it != step }?.let { model ->
            selectModel(model)
            devSteps.removeFirstOrNull()?.let(::runDevStep)
            return@invokeLater
        }
        val edit = step.removePrefix("edit:").takeIf { it != step }
        if (edit != null) state.items.lastOrNull { it is UserItem }?.let { editMessage(it as UserItem) }
        suggest(edit ?: step)
        send()
        // Handled without a turn (e.g. "/model haiku"): go on to the next step.
        if (!state.busy) devSteps.removeFirstOrNull()?.let(::runDevStep)
    }, ModalityState.nonModal())

    /**
     * Shows Claude's edit in open editors right away and, when the CLI reported the text before the edit, adds the
     * file to the review tab.
     */
    private fun fileEdited(path: String, result: JsonObject?) {
        val baseline = baselineOf(result)
        if (baseline == null || PlanFiles.isPlan(path)) {
            ide.refreshFile(path)
            return
        }
        reviews.recordEdit(path, baseline.text)
        ReviewService.key(path).let { if (it !in state.editedFiles) state.editedFiles += it }
        turnEditedPaths += ReviewService.key(path)
        currentTurn?.let { checkpoints.record(it.key, ReviewService.key(path), baseline.text) }
        updateRestorable()
    }

    /**
     * Committed files the turn deleted (git's deletions now, less those when it started): each is put up for review
     * with its text from git, and kept for "Restore checkpoint". Calls [then] on the EDT with their review keys.
     */
    private fun reviewDeletions(turn: UserItem?, then: (List<String>) -> Unit) {
        val before = deletedBeforeTurn
        deletedBeforeTurn = null
        // Outside git (known by now, usually) there's nothing to look up: the card follows the turn at once.
        if (before == null || before.isDone && runCatching { before.get() }.getOrNull() == null) return then(emptyList())
        ApplicationManager.getApplication().executeOnPooledThread {
            val dir = File(workDir)
            val earlier = runCatching { before.get(10, TimeUnit.SECONDS) }.getOrNull()
            val now = GitDeletions.deleted(dir)
            val deleted = if (earlier == null || now == null) emptyMap() else {
                (now - earlier).take(GitDeletions.MAX_FILES)
                    .mapNotNull { path -> GitDeletions.original(dir, path)?.let { ReviewService.key(path) to it } }.toMap()
            }
            ApplicationManager.getApplication().invokeLater({
                deleted.forEach { (path, text) ->
                    reviews.recordDeletion(path, text)
                    if (path !in state.editedFiles) state.editedFiles += path
                    turn?.let { checkpoints.record(it.key, path, text) }
                }
                if (deleted.isNotEmpty()) updateRestorable()
                then(deleted.keys.toList())
            }, ModalityState.nonModal()) { disposed }
        }
    }

    private fun updateRestorable() {
        state.items.filterIsInstance<UserItem>().forEach { it.restorable = checkpoints.hasChangesFrom(it.key) }
    }

    // ---- ChatActions ----------------------------------------------------------------------------------------------

    override fun send() {
        if (state.input.text.isBlank() && state.attachments.isEmpty()) {
            // As in Cursor, Enter in an empty box is Proceed once Claude has given reproduction steps.
            if (DebugMode.pendingSteps(state) != null) proceedDebugging()
            return
        }
        if (sideQuestionFromInput()) return
        val editing = state.editing
        if (editing == null) {
            if (switchModelFromInput() || signInFromInput()) return
            if (state.busy) queueFromInput() else sendFromInput()
            return
        }
        replaceFrom(editing) {
            state.editing = null
            sendFromInput()
        }
    }

    private fun sendFromInput() = takeInput()?.let { (text, attachments) -> sendMessage(text, attachments) }

    override fun sendNow() {
        if (sideQuestionFromInput()) return
        if (!state.busy || state.editing != null || state.input.text.isBlank()) return send()
        // A slash command only runs as a message of its own, so it waits.
        if (slashCommand(state.input.text.toString()) != null) return send()
        takeInput()?.let { (text, attachments) -> sendWhileWorking(text, attachments) }
    }

    override fun stopAndSend() {
        // A side question doesn't need the agent stopped.
        if (sideQuestionFromInput()) return
        if (!state.busy || state.editing != null || state.input.text.isBlank()) return send()
        takeInput()?.let { (text, attachments) -> stopThenSend(QueuedMessage(state.newKey(), text, attachments)) }
    }

    override fun sendQueuedNow(message: QueuedMessage, stopFirst: Boolean) {
        if (!state.queued.remove(message)) return
        when {
            !state.busy -> sendMessage(message.text, message.attachments)
            stopFirst -> stopThenSend(message)
            slashCommand(message.text) != null -> state.queued.add(0, message)
            else -> sendWhileWorking(message.text, message.attachments)
        }
    }

    /**
     * Sends a message while Claude works. The CLI hands it to Claude at its next step, within the same turn (or as a
     * turn of its own if Claude finishes first; see ChatEventReducer.addMessageWhileWorking).
     */
    private fun sendWhileWorking(text: String, attachments: List<Attachment>) {
        reducer.addMessageWhileWorking(text, attachments)
        val message = ContextMessage.build(text, attachments, context.activeFileForMessage())
        val images = attachments.filterIsInstance<ImageAttachment>().map { it.mediaType to it.base64 }
        ide.saveAllDocumentsThen { toCli { session.sendUserMessage(message, images) } }
    }

    /** Stops Claude, then sends [message] first once the turn has ended; the rest of the queue follows as usual. */
    private fun stopThenSend(message: QueuedMessage) {
        state.queued.add(0, message)
        reducer.requestStop()
        toCli { session.interrupt() }
    }

    // ---- Side questions (/btw) ------------------------------------------------------------------------------------

    private val sideRuns = HashMap<String, ProgressIndicator>()

    /** A typed `/btw <question>` is answered on the side; the agent isn't sent anything. */
    private fun sideQuestionFromInput(): Boolean {
        val question = SideQuestions.question(state.input.text.toString()) ?: return false
        if (question.isEmpty()) {
            reducer.addNotice("Type a question after ${SideQuestions.COMMAND}.", isError = false)
            return true
        }
        takeInput()
        askSideQuestion(question)
        return true
    }

    private fun askSideQuestion(question: String) {
        val item = SideQuestion(state.newKey(), question).also { state.sideQuestions += it }
        val prompt = SideQuestions.prompt(state.items.toList(), question)
        val indicator = EmptyProgressIndicator().also { sideRuns[item.key] = it }
        val agent = backend
        val model = state.model
        background {
            // Outside the project, as for chat titles: Copilot's print mode keeps a chat per folder.
            val result = runCatching {
                InlineEditRunner.run(ChatTitle.workDir().path, prompt, model, indicator, SIDE_QUESTION_FAILED, agent)
            }
            onEdt {
                sideRuns.remove(item.key)
                if (indicator.isCanceled) return@onEdt
                result.onSuccess { item.answer = it.trim() }
                    .onFailure { item.error = it.message ?: SIDE_QUESTION_FAILED }
            }
        }
    }

    override fun dismissSideQuestion(question: SideQuestion) {
        sideRuns.remove(question.key)?.cancel()
        state.sideQuestions.remove(question)
    }

    /** While Claude works, a message waits its turn; it can still be removed or edited until it's sent. */
    private fun queueFromInput() = takeInput()?.let { (text, attachments) -> state.queued += QueuedMessage(state.newKey(), text, attachments) }

    /** The typed message and its context, clearing the message box; null if there's neither. */
    private fun takeInput(): Pair<String, List<Attachment>>? {
        val text = state.input.text.toString().trim()
        if (text.isEmpty() && state.attachments.isEmpty()) return null
        val attachments = state.attachments.toList()
        state.input.clearText()
        state.attachments.clear()
        state.mention = null
        state.slash = null
        return text to attachments
    }

    private fun sendNextQueued() {
        if (state.busy || state.editing != null) return
        val next = state.queued.removeFirstOrNull() ?: return
        sendMessage(next.text, next.attachments)
    }

    override fun unqueue(message: QueuedMessage, edit: Boolean) {
        if (!state.queued.remove(message) || !edit) return
        restoreToInput(listOf(message))
    }

    /** Puts [messages] back in the message box, before anything already typed there. */
    private fun restoreToInput(messages: List<QueuedMessage>) {
        val typed = state.input.text.toString().trim()
        state.input.setTextAndPlaceCursorAtEnd((messages.map { it.text } + typed).filter { it.isNotEmpty() }.joinToString("\n\n"))
        state.attachments.addAll(0, messages.flatMap { it.attachments }.filter { new -> state.attachments.none { it.key == new.key } })
        state.focusRequests++
    }

    private fun sendMessage(text: String, attachments: List<Attachment>) {
        notifier.clear()
        if (state.items.isEmpty()) {
            firstMessage = text
            // Until the agent names it (agentTitle, nameChat).
            if (customTitle == null) onTitle(text.lineSequence().first())
        }
        reducer.addUserMessage(text, attachments)
        currentTurn = (state.items.last() as UserItem).also { checkpoints.startTurn(it.key) }
        deletedBeforeTurn = ApplicationManager.getApplication().executeOnPooledThread<Set<String>?> { GitDeletions.deleted(File(workDir)) }
        if (slashCommand(text) != null) {
            // The CLI runs it only when the message starts with it, so nothing goes before it, and attached files
            // become its arguments.
            val mentions = attachments.filterIsInstance<FileAttachment>().joinToString(" ", transform = ContextMessage::mention)
            val command = listOf(text, mentions).filter { it.isNotEmpty() }.joinToString(" ")
            ide.saveAllDocumentsThen { toCli { session.sendUserMessage(command) } }
            return
        }
        // Rejected or restored changes are mentioned so Claude doesn't assume the files still hold what it wrote.
        val withContext = ContextMessage.build(text, attachments, context.activeFileForMessage())
        val notes = listOfNotNull(reviews.takeRejectionNote(), modeNote()) + notesForAgent
        notesForAgent.clear()
        val message = (notes + withContext).joinToString("\n\n")
        val images = attachments.filterIsInstance<ImageAttachment>().map { it.mediaType to it.base64 }
        // Send after open editors are saved, so Claude reads the user's latest edits.
        ide.saveAllDocumentsThen { toCli { session.sendUserMessage(message, images) } }
    }

    /** What a message in Ask or Debug mode tells Claude about the mode. */
    private fun modeNote(): String? = when (state.mode.id) {
        ASK -> ASK_MODE_NOTE
        DebugMode.ID -> if (debugExplained) DebugMode.REMINDER else DebugMode.note(debugLogFile).also { debugExplained = true }
        else -> null
    }

    override fun proceedDebugging() {
        if (DebugMode.pendingSteps(state) == null) return
        val typed = takeInput()
        sendMessage(typed?.first ?: DebugMode.PROCEED_MESSAGE, typed?.second.orEmpty())
    }

    /** Has Claude remove its logging, in Agent mode as in Cursor. */
    override fun markFixed() {
        if (DebugMode.pendingSteps(state) == null) return
        val typed = takeInput()
        selectMode(PermissionMode.CHOICES.first())
        sendMessage(listOfNotNull(DebugMode.MARK_FIXED_MESSAGE, typed?.first).joinToString(" "), typed?.second.orEmpty())
    }

    /** Adds a file, or lines of it, to the next message's context (Ask Claude About Selection). */
    fun attachFile(path: String, lines: IntRange?, isDirectory: Boolean = false) =
        context.attach(FileAttachment(state.newKey(), path, isDirectory, lines))

    override fun removeAttachment(attachment: Attachment) = context.remove(attachment)

    override fun expandAttachment(attachment: TextAttachment) = context.expand(attachment)

    /** Adds output from the Run console or Logcat (or other text) to the next message's context, as a chip. */
    fun attachText(source: String, text: String) = context.attachText(source, text)

    /**
     * Sends [text] with [attachments], as from the right-click menus: right away, or queued while Claude works (or
     * while a message is being edited), like a message typed then.
     */
    fun ask(text: String, attachments: List<Attachment>) {
        if (state.busy || state.editing != null) state.queued += QueuedMessage(state.newKey(), text, attachments)
        else sendMessage(text, attachments)
    }

    /** A fresh copy of a file attachment with this chat's own key, for context coming from outside the chat. */
    fun newFileAttachment(path: String, isDirectory: Boolean, lines: IntRange?) = FileAttachment(state.newKey(), path, isDirectory, lines)

    fun newTextAttachment(source: String, text: String) = TextAttachment(state.newKey(), source, text)

    fun focusInput() {
        state.focusRequests++
    }

    override fun compact() = ask(COMPACT, emptyList())

    override fun compactWithFocus() {
        val typed = state.input.text.toString().trim()
        val focus = typed.removePrefix(COMPACT).trim()
        state.input.setTextAndPlaceCursorAtEnd("$COMPACT $focus".trimEnd() + " ")
        state.focusRequests++
    }

    override fun newChat() = AgentChatToolWindowFactory.withChat(project, newChat = true) { it.focusInput() }

    // ---- Voice input ----------------------------------------------------------------------------------------------

    private val voice by lazy { VoiceController(state, ::background, ::onEdt) }

    override fun toggleVoice() = voice.toggle()

    override fun cancelVoice() = voice.cancel()

    override fun openVoiceSettings() = ShowSettingsUtil.getInstance().showSettingsDialog(project, AgentChatConfigurable::class.java)

    // ---- Message actions ------------------------------------------------------------------------------------------

    override fun copyText(text: String) = ide.copyToClipboard(text)

    override fun insertCode(code: String) = ide.insertAtCaret(code) {
        reducer.addNotice("Open a file in the editor to insert code there.", isError = false)
    }

    override fun applyCode(block: MarkdownSegment.Code) = ApplyCode.start(project, block.code, block.language, block.path) { message ->
        reducer.addNotice(message, isError = true)
    }

    override fun editMessage(item: UserItem) {
        if (!canRewrite(item)) return
        state.editing = item
        state.input.setTextAndPlaceCursorAtEnd(item.text)
        state.attachments.clear()
        state.attachments += item.attachments
        state.focusRequests++
    }

    override fun cancelEdit() {
        state.editing = null
        state.input.clearText()
        state.attachments.clear()
    }

    override fun retry(item: UserItem) {
        if (!canRewrite(item)) return
        replaceFrom(item) { sendMessage(item.text, item.attachments) }
    }

    private fun canRewrite(item: UserItem): Boolean {
        if (!session.canForkAtMessage) {
            // The agent would keep the rest of the conversation, or a new session would lose all of it.
            reducer.addNotice("${backend.displayName} can't go back to an earlier message. Send a new message instead.", isError = false)
            return false
        }
        val first = state.items.firstOrNull { it is UserItem } === item
        if (!session.canForkAt(item.forkPoint, first)) {
            // A reopened chat's messages have no cursor to go back to; a new session would lose the conversation.
            reducer.addNotice("${backend.displayName} can only go back to messages sent since this chat was opened.", isError = false)
            return false
        }
        if (state.busy) {
            reducer.addNotice("Wait for the agent to finish, or stop it, first.", isError = false)
            return false
        }
        return item in state.items
    }

    /**
     * Removes [item] and everything after it, from the view and from the CLI session (continued from a copy that
     * ends just before it), then runs [then]. If Claude changed files since, asks whether to undo those changes too.
     */
    private fun replaceFrom(item: UserItem, then: () -> Unit) {
        val files = checkpoints.restoreTo(item.key)
        val proceed = {
            val index = state.items.indexOf(item)
            if (index >= 0) state.items.subList(index, state.items.size).clear()
            checkpoints.dropFrom(item.key)
            updateRestorable()
            reducer.continueAfter(item.forkPoint)
            toCli {
                session.forkAt(item.forkPoint)
                onEdt(then)
            }
        }
        if (files.isEmpty()) {
            proceed()
            return
        }
        // A dialog from a Compose click or key handler needs invokeLater (see IdeBridge).
        ApplicationManager.getApplication().invokeLater({
            val names = files.keys.joinToString("\n") { "  " + it.removePrefix("${project.basePath}/") }
            val answer = Messages.showYesNoCancelDialog(
                project,
                "The agent changed these files after this message. Undo those changes too?\n\n$names",
                "Replace Message",
                "Undo Changes",
                "Keep Changes",
                "Cancel",
                Messages.getQuestionIcon(),
            )
            when (answer) {
                Messages.YES -> reviews.restore(files) { proceed() }
                Messages.NO -> proceed()
            }
        }, ModalityState.nonModal(), project.disposed)
    }

    // ---- Agent ----------------------------------------------------------------------------------------------------

    /** The chat's agent in the UI: its name, sign-in card and models (Claude's catalog, or the agent's own). */
    private fun showAgent() {
        state.agent = backend.id
        state.canEditMessages = session.canForkAtMessage
        state.installHint = backend.installHint.takeIf { backend.id in state.notInstalled }
        state.signIn = backend.signIn.text
        state.models = emptyList()
        state.commands = emptyList()
        state.model = if (isClaude) AgentChatSettings.options.model else null
        state.effort = if (isClaude) AgentChatSettings.options.effort else null
        if (isClaude) loadCatalog()
    }

    /**
     * Switches a chat that hasn't started to another agent; the choice sticks for new chats, like the model's. An agent
     * that isn't installed can be picked too: the chat then offers to install it.
     */
    override fun selectAgent(id: String) {
        val next = AgentBackends.byId(id)
        if (next === backend) return
        if (!canSwitchAgent()) {
            reducer.addNotice("A chat keeps its agent once it has started. Open a new chat to use ${next.displayName}.", isError = false)
            return
        }
        switchAgent(next)
        AgentChatSettings.options.agent = next.id
    }

    private fun canSwitchAgent() = state.items.isEmpty() && !state.busy && session.sessionId == null

    /**
     * Looks for every agent's CLI again; with [pickInstalled], a chat whose agent isn't installed switches to the
     * first one that is (a first chat, when the user hasn't chosen one).
     */
    private fun recheckAgents(pickInstalled: Boolean) = background {
        val missing = AgentBackends.ALL.filterNot { it.isInstalled() }.map { it.id }.toSet()
        onEdt {
            state.notInstalled = missing
            val installed = AgentBackends.ALL.firstOrNull { it.id !in missing }
            if (pickInstalled && backend.id in missing && installed != null && canSwitchAgent()) {
                LOG.info("${backend.displayName} isn't installed; the chat uses ${installed.displayName}")
                switchAgent(installed)
            } else {
                state.installHint = backend.installHint.takeIf { backend.id in missing }
            }
        }
    }

    override fun recheckAgents() = recheckAgents(pickInstalled = false)

    override fun installAgent(id: String) {
        val agent = AgentBackends.byId(id)
        // A dialog can't open inside a Compose click handler.
        ApplicationManager.getApplication().invokeLater({
            if (disposed) return@invokeLater
            state.installing = agent.id
            AgentInstaller.install(project, agent) { installed ->
                if (disposed) return@install
                state.installing = null
                recheckAgents(pickInstalled = false)
                if (installed && agent.id != backend.id && canSwitchAgent()) selectAgent(agent.id)
            }
        }, ModalityState.nonModal(), project.disposed)
    }

    /** Switches this chat, which hasn't started, to [next]. */
    private fun switchAgent(next: AgentBackend) {
        val old = session
        backend = next
        session = newSession()
        Disposer.register(this, session)
        session.setMode(state.mode)
        toCli { Disposer.dispose(old) }
        showAgent()
        loadRecentChats()
        LOG.info("Chat switched to ${next.displayName}")
    }

    // ---- History --------------------------------------------------------------------------------------------------

    /** This project's past chats with the chat's agent, with the names given to them here ([ChatTitles]). */
    private fun pastChats(): List<SessionInfo> = titles.applyTo(project.basePath?.let(backend::history).orEmpty())

    private fun loadRecentChats() = background {
        val sessions = pastChats()
        onEdt { state.recent = sessions }
    }

    override fun openHistory() = background {
        val sessions = pastChats()
        onEdt {
            val open = state.history
            if (open != null) open.sessions = sessions else state.history = HistoryState(sessions)
        }
    }

    override fun closeHistory() {
        state.history = null
        state.focusRequests++
    }

    override fun openSession(session: SessionInfo) {
        state.history = null
        if (session.id == this.session.sessionId) return
        // A chat that has started can't switch sessions; the past chat gets its own tab.
        if (state.items.isNotEmpty() || this.session.sessionId != null) {
            openInNewChat(session)
            return
        }
        load(session)
    }

    /**
     * Shows a past chat and continues it from the next message: Claude's from its transcript (then `--resume`),
     * an ACP agent's as the agent replays it.
     */
    fun load(session: SessionInfo, then: () -> Unit = {}) {
        onTitle(session.title)
        val file = session.file
        if (file == null) {
            state.status = "Opening the chat…"
            toCli {
                try {
                    this.session.openPast(session.id)
                } finally {
                    onEdt {
                        reducer.endTurn()
                        state.focusRequests++
                        LOG.info("Reopened ${backend.displayName} chat ${session.id} (${state.items.size} items)")
                        then()
                    }
                }
            }
            return
        }
        background {
            val entries = ChatHistory.load(file)
            onEdt {
                reducer.continueAfter(TranscriptReplay.replay(entries, state))
                this.session.resume(session.id)
                state.focusRequests++
                LOG.info("Reopened chat ${session.id} (${state.items.size} items)")
                then()
            }
        }
    }

    /** Claude's chats are renamed in their transcript; other agents' in [ChatTitles], as they can't rename them. */
    override fun renameSession(session: SessionInfo, title: String) = background {
        if (session.file != null) ChatHistory.rename(session, title) else titles.rename(session.agent, session.id, title)
        if (session.id == this.session.sessionId) onEdt { customTitle = title; onTitle(title) }
        openHistory()
        loadRecentChats()
    }

    /**
     * Names the chat [title], from its tab's Rename: the tab and the history. Claude's goes in its transcript, as
     * `/rename` does, so the terminal shows it too; other agents' in [ChatTitles].
     */
    fun rename(title: String) {
        customTitle = title
        onTitle(title)
        unsavedTitle = title
        saveTitle()
    }

    /**
     * The agent named the chat (Cursor, Antigravity; Codex once it has): the tab takes the name, unless the user
     * renamed it or it's only the first message again (Codex and Copilot start with that).
     */
    private fun agentTitle(title: String) {
        if (customTitle != null) return
        val first = firstMessage
        if (first != null && ChatTitle.isJustTheMessage(title, first)) return
        named = true
        onTitle(title)
    }

    /**
     * After the first reply, a chat the agent hasn't named is named by asking its agent once, in the background
     * (Settings: Name chats). Claude's name goes in its transcript as its own titles do, others' in [ChatTitles], so
     * the history shows it too. A name the user gives meanwhile wins.
     */
    private fun nameChat() {
        val message = firstMessage ?: return
        if (named || nameRequested || customTitle != null || !AgentChatSettings.options.nameChats) return
        nameRequested = true
        val reply = state.items.filterIsInstance<AssistantTextItem>().joinToString("\n") { it.text }
        val agent = backend
        val id = session.sessionId
        background {
            val name = try {
                // Claude's quickest model is enough for a name; the other agents' print modes pick their own. Run
                // outside the project: Copilot's print mode keeps a chat per folder, which would show in its history.
                val dir = ChatTitle.workDir().path
                ChatTitle.clean(InlineEditRunner.run(dir, ChatTitle.prompt(message, reply), "haiku", EmptyProgressIndicator(), agent = agent))
            } catch (e: Exception) {
                LOG.info("Couldn't name the chat: ${e.message}")
                null
            } ?: return@background
            onEdt {
                if (customTitle != null || named || disposed) return@onEdt
                named = true
                onTitle(name)
                if (id != null) background { saveGeneratedTitle(agent, id, name) }
            }
        }
    }

    /** Keeps a name asked of the agent where the history finds it: Claude's transcript, or [ChatTitles]. */
    private fun saveGeneratedTitle(agent: AgentBackend, id: String, name: String) {
        if (agent !== ClaudeBackend) {
            titles.rename(agent.id, id, name)
        } else {
            val file = ChatHistory.transcript(workDir, id).takeIf { it.isFile } ?: return
            ChatHistory.nameGenerated(file, id, name)
        }
        loadRecentChats()
    }

    /**
     * Saves [unsavedTitle] once the chat has a session: other agents' right away, Claude's once its transcript exists
     * (after the chat's first message).
     */
    private fun saveTitle() {
        val title = unsavedTitle ?: return
        val id = session.sessionId ?: return
        if (!isClaude) {
            titles.rename(backend.id, id, title)
            unsavedTitle = null
            loadRecentChats()
            return
        }
        background {
            val file = ChatHistory.transcript(workDir, id).takeIf { it.isFile } ?: return@background
            ChatHistory.rename(SessionInfo(id, file, title, file.lastModified()), title)
            onEdt { if (unsavedTitle == title) unsavedTitle = null }
            loadRecentChats()
        }
    }

    override fun deleteSession(session: SessionInfo) {
        // A dialog from a Compose click handler needs invokeLater (see IdeBridge).
        ApplicationManager.getApplication().invokeLater({
            if (session.id == this.session.sessionId) {
                Messages.showInfoMessage(project, "This chat is open here. Close its tab first.", "Delete Chat")
                return@invokeLater
            }
            val answer = Messages.showOkCancelDialog(
                project,
                "Delete \u201c${session.title}\u201d? Its transcript is removed and it can't be continued.",
                "Delete Chat",
                "Delete",
                "Cancel",
                Messages.getWarningIcon(),
            )
            if (answer != Messages.OK) return@invokeLater
            background {
                ChatHistory.delete(session)
                openHistory()
                loadRecentChats()
            }
        }, ModalityState.nonModal(), project.disposed)
    }

    override fun restoreCheckpoint(item: UserItem) {
        if (state.busy) {
            reducer.addNotice("Wait for the agent to finish, or stop it, before restoring a checkpoint.", isError = false)
            return
        }
        val files = checkpoints.restoreTo(item.key)
        if (files.isEmpty()) return
        // A dialog from a Compose click handler needs invokeLater (see IdeBridge).
        ApplicationManager.getApplication().invokeLater({
            val names = files.keys.joinToString("\n") { "  " + it.removePrefix("${project.basePath}/") }
            val answer = Messages.showOkCancelDialog(
                project,
                "Put these files back as they were before this message?\n\n$names\n\n" +
                    "Changes made by shell commands aren't restored. Each file's restore can be undone in its editor.",
                "Restore Checkpoint",
                "Restore",
                "Cancel",
                Messages.getQuestionIcon(),
            )
            if (answer != Messages.OK) return@invokeLater
            reviews.restore(files) {
                checkpoints.dropFrom(item.key)
                updateRestorable()
                val label = filesLabel(files.size)
                reducer.addNotice("Restored $label to before \u201c${item.text.lineSequence().first().take(60)}\u201d.", isError = false)
                notesForAgent += "(From the IDE: the user restored $label to how they were before their message " +
                    "\u201c${item.text.take(200)}\u201d, undoing your later changes to: " +
                    files.keys.joinToString(", ") { it.removePrefix("${project.basePath}/") } +
                    ". Read them again before editing them.)"
            }
        }, ModalityState.nonModal(), project.disposed)
    }

    override fun includeActiveFile(included: Boolean) {
        state.activeFileIncluded = included
    }

    override fun mentionChanged(query: String?, start: Int) = context.mentionChanged(query, start)

    override fun moveMentionSelection(delta: Int) = context.moveMentionSelection(delta)

    override fun pickMention(match: FileMatch) = context.pickMention(match)

    override fun pasteAttachments(): Boolean = context.paste()

    override fun canDrop(transferable: Transferable): Boolean = context.canDrop(transferable)

    override fun drop(transferable: Transferable): Boolean = context.add(transferable)

    override fun openMcpSettings() = ShowSettingsUtil.getInstance().showSettingsDialog(project, McpServersConfigurable::class.java)

    override fun signInToMcp(name: String) = toCli {
        val mcp = session.mcp ?: return@toCli
        mcp.authenticate(name) { url, error ->
            onEdt {
                if (error != null) {
                    reducer.addNotice("Couldn't sign in to $name: $error", isError = true)
                    return@onEdt
                }
                if (url != null) {
                    openInBrowser(url)
                    reducer.addNotice("Finish signing in to $name in your browser; the chat connects to it afterwards.", isError = false)
                }
                watchMcp(name, MCP_WATCH_TRIES)
            }
        }
    }

    override fun reconnectMcp(name: String) = toCli {
        val mcp = session.mcp ?: return@toCli
        mcp.reconnect(name) { error ->
            onEdt {
                error?.let { reducer.addNotice("Couldn't reconnect $name: $it", isError = true) }
                refreshMcp()
            }
        }
    }

    /** Opens MCP sign-in pages; tests replace it. */
    internal var openInBrowser: (String) -> Unit = { BrowserUtil.browse(it) }

    /** Updates the MCP indicator from the agent's server status, then calls [then] with the servers. */
    private fun refreshMcp(then: (List<McpStatus>) -> Unit = {}) = toCli {
        val mcp = session.mcp ?: return@toCli
        mcp.status { servers ->
            onEdt {
                state.mcpServers = servers
                then(servers)
            }
        }
    }

    /** Checks [name] every few seconds while sign-in may still be finishing in the browser. */
    private fun watchMcp(name: String, triesLeft: Int) {
        refreshMcp { servers ->
            val status = servers.firstOrNull { it.name == name }
            if (triesLeft <= 1 || disposed || status == null || !(status.needsAuth || status.status == "pending")) return@refreshMcp
            AppExecutorUtil.getAppScheduledExecutorService().schedule({ onEdt { watchMcp(name, triesLeft - 1) } }, MCP_WATCH_SECONDS, TimeUnit.SECONDS)
        }
    }

    override fun stop() {
        // Stopping stops everything: queued messages go back to the message box instead of being sent.
        if (state.queued.isNotEmpty()) {
            restoreToInput(state.queued.toList())
            state.queued.clear()
        }
        reducer.requestStop()
        toCli { session.interrupt() }
    }

    /** "⌘⇧J focuses this box · ⌥⌘K edits selected code", from the keymap as the user has it. */
    private fun shortcutTips(): String = listOfNotNull(
        KeymapUtil.getFirstKeyboardShortcutText("AgentChat.FocusChat").takeIf { it.isNotEmpty() }?.let { "$it focuses this box" },
        KeymapUtil.getFirstKeyboardShortcutText("AgentChat.InlineEdit").takeIf { it.isNotEmpty() }?.let { "$it edits selected code in place" },
        KeymapUtil.getFirstKeyboardShortcutText("AgentChat.ToggleActivity").takeIf { it.isNotEmpty() }?.let { "$it shows activity" },
    ).joinToString(" · ")

    // ---- Slash commands and models ----------------------------------------------------------------------------------

    /** The command [text] starts with, if it names one the CLI offers (so a path like /tmp/x isn't taken for one). */
    private fun slashCommand(text: String): SlashCommand? {
        if (!text.startsWith("/")) return null
        val name = text.drop(1).takeWhile { !it.isWhitespace() }
        return state.commands.firstOrNull { it.name == name || name in it.aliases }
    }

    /** Reads the CLI's models and commands for the picker and the `/` list (cached per project). */
    private fun loadCatalog() {
        CliCatalog.cached(workDir)?.let(::applyCatalog) ?: background { CliCatalog.load(workDir)?.let { onEdt { applyCatalog(it) } } }
    }

    private fun applyCatalog(catalog: CliCatalog.Catalog) {
        LOG.info("CLI offers ${catalog.models.size} models and ${catalog.commands.size} commands")
        state.models = catalog.models
        // A running chat may already have newer commands from the CLI.
        if (state.commands.isEmpty()) state.commands = catalog.commands
        // A "/" typed before the commands arrived lists them now.
        if (state.slash == null) ContextMessage.slashQuery(state.input.text, state.input.selection.end)?.let { slashChanged(it.first, it.second) }
    }

    override fun slashChanged(query: String?, start: Int) {
        // `/btw` is the plugin's own, for every agent; only as the message's start.
        val commands = if (start == 0) listOf(SideQuestions.SLASH) + state.commands.filter { it.name != SideQuestions.SLASH.name } else state.commands
        state.slash = query?.let { SlashState(it, CliCatalog.match(commands, it), start = start) }?.takeIf { it.results.isNotEmpty() }
    }

    override fun moveSlashSelection(delta: Int) {
        val slash = state.slash ?: return
        state.slash = SlashState(slash.query, slash.results, (slash.selected + delta).mod(slash.results.size), slash.start)
    }

    override fun pickSlash(command: SlashCommand) {
        val slash = state.slash
        if (slash != null && slash.start > 0) {
            // Later in the message it stays where it was typed: the CLI doesn't run it, but Claude reads it there and
            // invokes the skill itself.
            val end = (slash.start + 1 + slash.query.length).coerceAtMost(state.input.text.length)
            val spaced = state.input.text.getOrNull(end)?.isWhitespace() == true
            state.input.edit {
                replace(slash.start, end, if (spaced) "/${command.name}" else "/${command.name} ")
                selection = TextRange(slash.start + command.name.length + 2)
            }
            state.slash = null
            state.focusRequests++
            return
        }
        val text = state.input.text.toString()
        val rest = text.drop(1).dropWhile { !it.isWhitespace() }.trimStart()
        state.input.setTextAndPlaceCursorAtEnd("/${command.name} $rest")
        state.slash = null
        state.focusRequests++
    }

    /**
     * `/model <name>` typed in the chat goes through the picker's `set_model` instead of the CLI's command, which is
     * ignored after a `set_model` when it names the model the chat was launched with (see docs/PROTOCOL.md).
     */
    private fun switchModelFromInput(): Boolean {
        val name = MODEL_COMMAND.matchEntire(state.input.text.trim())?.groupValues?.get(1) ?: return false
        val option = state.models.firstOrNull { it.value.equals(name, ignoreCase = true) || it.displayName.equals(name, ignoreCase = true) }
            ?: return false
        takeInput()
        selectModel(option.value)
        reducer.addNotice("Model: ${CliCatalog.label(state.models, state.model)}", isError = false)
        return true
    }

    // ---- Signing in ------------------------------------------------------------------------------------------------

    private var login: CliLogin? = null

    /** `/login`: the CLI can't run it in a chat, so the chat shows its own sign-in card. */
    private fun signInFromInput(): Boolean {
        if (!state.input.text.trim().toString().equals("/login", ignoreCase = true)) return false
        takeInput()
        state.items += LoginItem(state.newKey(), retry = null, text = state.signIn)
        return true
    }

    /** Runs the agent's sign-in command; [console] picks the card's second way to sign in (Claude's Console). */
    override fun signIn(item: LoginItem, console: Boolean) {
        login?.let(Disposer::dispose)
        item.status = LoginStatus.Waiting
        item.url = null
        item.detail = null
        val signIn = backend.signIn
        val command = signIn.command(console)
        if (command == null) {
            item.status = LoginStatus.Failed
            item.detail = "Could not find the ${backend.displayName} CLI."
            return
        }
        lateinit var runner: CliLogin
        runner = CliLogin(
            command,
            workDir,
            onUrl = { url -> onEdt { item.url = url } },
            onExit = { exitCode, output ->
                val account = if (exitCode == 0) signIn.account(workDir, output) else null
                onEdt { signedIn(item, runner, account, exitCode, output) }
            },
        )
        login = runner
        Disposer.register(this, runner)
        background {
            runCatching { runner.start() }.onFailure { error ->
                onEdt {
                    item.status = LoginStatus.Failed
                    item.detail = error.message
                }
            }
        }
    }

    override fun sendLoginCode(item: LoginItem, code: String) {
        val runner = login ?: return
        if (code.isNotBlank()) background { runner.sendCode(code) }
    }

    /** Ends [item]'s sign-in; once signed in, the CLI starts again (it reads the sign-in when it starts) and the message that failed goes again. */
    private fun signedIn(item: LoginItem, runner: CliLogin, account: String?, exitCode: Int, output: String) {
        if (login === runner) login = null
        Disposer.dispose(runner)
        if (account == null) {
            item.status = LoginStatus.Failed
            item.detail = output.lines().lastOrNull { it.isNotBlank() && !it.contains("https://") }
                ?: "Sign-in didn't finish (exit code $exitCode)."
            return
        }
        item.status = LoginStatus.Done
        item.detail = "Signed in as $account."
        LOG.info("Signed in to ${backend.displayName}")
        val retry = item.retry?.takeIf { it in state.items && !state.busy }
        if (retry == null) {
            toCli { session.restart() }
            return
        }
        replaceFrom(retry) {
            reducer.addNotice("Signed in as $account.", isError = false)
            sendMessage(retry.text, retry.attachments)
        }
    }

    /**
     * A shell command that only reads files inside the project runs without asking, as Read and Grep do (see
     * [ReadOnlyCommands]). Returns whether [event] was such a request.
     */
    private fun approveReadOnly(event: AgentEvent.PermissionRequested): Boolean {
        if (!AgentChatSettings.options.autoApproveReads) return false
        val tool = event.toolName
        val input = event.input ?: return false
        fun field(name: String) = input.get(name)?.takeIf { it.isJsonPrimitive }?.asString
        val what = when (tool) {
            // Agents on Windows run PowerShell through the same tool (Antigravity's `Get-ChildItem … | …`).
            "Bash", "PowerShell" -> field("command")?.takeIf {
                ReadOnlyCommands.isReadOnlyInside(it, File(workDir)) || PowerShellReadOnly.isReadOnlyInside(it, File(workDir))
            }
            // Claude's file tools ask for files outside the project, e.g. a design it unzipped into /tmp.
            in READ_TOOLS -> {
                val paths = listOfNotNull(field("file_path"), field("notebook_path"), field("path"), field("pattern")?.takeIf { tool == "Glob" && isAbsolutePattern(it) })
                paths.takeIf { it.isNotEmpty() && it.all { p -> ReadOnlyCommands.isReadableInside(p, File(workDir)) } }?.joinToString()
            }
            else -> null
        } ?: return false
        LOG.info("Read-only $tool inside the project, allowed: ${what.lineSequence().first().take(200)}")
        toCli { session.answerPermission(event.requestId, true, input) }
        return true
    }

    /**
     * Allows, without asking, a test or code analysis command (Settings: Run tests and code analysis without asking)
     * or a request an "Always allow" given here covers ([AllowRules]). Returns whether it did.
     */
    private fun approveTestsAndRules(event: AgentEvent.PermissionRequested): Boolean {
        val input = event.input
        val command = input?.get("command")?.takeIf { it.isJsonPrimitive }?.asString
        val why = when {
            event.toolName in setOf("Bash", "PowerShell") && command != null && AgentChatSettings.options.autoApproveTests &&
                TestCommands.isTestOrAnalysis(command, File(workDir)) -> "Tests or analysis"
            allowRules.allows(event.toolName, input) -> "Always allowed"
            else -> return false
        }
        LOG.info("$why, allowed: ${event.toolName} ${event.detail.lineSequence().first().take(200)}")
        toCli { session.answerPermission(event.requestId, true, input) }
        return true
    }

    /** A request whose agent offers no "Always allow" (Antigravity) gets the plugin's own, when there's a safe rule. */
    private fun withAlwaysAllow(event: AgentEvent.PermissionRequested): AgentEvent.PermissionRequested {
        if (event.alwaysOptions.isNotEmpty()) return event
        val option = AllowRules.optionFor(event.toolName, event.input) ?: return event
        return event.copy(alwaysOptions = listOf(option))
    }

    private fun isAbsolutePattern(pattern: String) =
        pattern.startsWith("/") || pattern.startsWith("~") || pattern.startsWith("\\") || (pattern.length > 1 && pattern[1] == ':') ||
            pattern.split('/', '\\').any { it == ".." }

    /**
     * Ask mode: Claude may read and search, but a request to edit a file or run a command that needs approval is
     * declined without asking. Returns whether [event] was such a request.
     */
    private fun declineInAskMode(event: AgentEvent.PermissionRequested): Boolean {
        if (state.mode.id != ASK || event.toolName !in ASK_MODE_DECLINED) return false
        LOG.info("Ask mode: declined ${event.toolName}")
        toCli { session.answerPermission(event.requestId, false, event.input, denyMessage = ASK_MODE_DENIAL) }
        return true
    }

    override fun selectModel(value: String) {
        state.model = value.takeUnless { it == CliCatalog.DEFAULT }
        // Like Cursor, the choice sticks: new chats start with it.
        if (isClaude) AgentChatSettings.options.model = state.model
        toCli { session.setModel(value) }
    }

    override fun selectEffort(level: String?) {
        state.effort = level
        // Sticks like the model: new chats start with it.
        if (isClaude) AgentChatSettings.options.effort = level
        toCli { session.setEffort(level) }
    }

    override fun selectMode(mode: PermissionMode) {
        if (mode.id != DebugMode.ID) debugExplained = false
        state.mode = mode
        toCli { session.setMode(mode) }
    }

    override fun answer(item: PermissionItem, allowed: Boolean, always: AlwaysAllowOption?) {
        if (item.outcome != null) return
        notifier.clear()
        reducer.answered(item, allowed, always)
        // The plugin's own "Always allow" (AllowRules) is kept here; the agent only hears "allow".
        val pluginRule = always?.suggestion?.get(AllowRules.RULE_KEY)?.takeIf { it.isJsonPrimitive }?.asString
        if (allowed && pluginRule != null) allowRules.add(pluginRule)
        val updatedPermissions = always?.takeIf { pluginRule == null }?.let { JsonArray().apply { add(it.suggestion) } }
        toCli { session.answerPermission(item.requestId, allowed, item.input, updatedPermissions) }
    }

    override fun review(item: PermissionItem) {
        item.input?.let { ide.showDiff(item.toolName, it) }
    }

    override fun showDiff(item: ToolItem) {
        item.input?.let { ide.showDiff(item.name, it) }
    }

    override fun openFile(path: String) = ide.openFile(path)

    override fun openLink(url: String) = ide.openLink(url)

    override fun suggest(prompt: String) {
        state.input.setTextAndPlaceCursorAtEnd(prompt)
        state.focusRequests++
    }

    override fun openPlan(item: PlanItem) {
        LOG.info("Opening plan \"${item.title}\"")
        background {
            val path = planFile(item).path
            onEdt {
                item.openedPath = path
                offerPlan(item)
                ide.openPlanTab(path) { reducer.addNotice(it, isError = true) }
            }
        }
    }

    /** The plan's tab offers what its card does: Build while the plan can be built, Keep planning while Claude waits. */
    private fun offerPlan(item: PlanItem) {
        val path = item.openedPath ?: return
        if (!item.buildable) {
            resolvePlan(item)
            return
        }
        val waiting = item.outcome == null
        plans.register(path, PlanService.PendingPlan(build = { buildPlan(item, it) }, revise = if (waiting) ({ revisePlan(item) }) else null))
        pendingPlanPaths += path
    }

    override fun buildPlan(item: PlanItem, autoAcceptEdits: Boolean) {
        if (!item.buildable) return
        notifier.clear()
        val waiting = item.outcome == null
        item.built = true
        reducer.answeredPlan(
            item,
            if (autoAcceptEdits) "Building · edits are accepted automatically" else "Building · asking before each edit",
            building = waiting,
        )
        resolvePlan(item)
        if (!waiting) return buildFromFile(item, autoAcceptEdits)
        background {
            ide.saveAndReadFile(planFile(item).path) { edited ->
                // Send the plan as it is now in the editor tab, including the user's edits.
                val input = item.input.deepCopy().apply { addProperty("plan", edited ?: item.planText) }
                val switchMode = if (autoAcceptEdits) JsonArray().apply { add(ACCEPT_EDITS_FOR_SESSION) } else null
                toCli { session.answerPermission(item.requestId, true, input, switchMode) }
            }
        }
    }

    /**
     * Builds a plan Claude no longer waits on (after Keep planning, or revised without presenting it again), as Cursor
     * does: leave plan mode and send a message asking Claude to implement the plan file, attached.
     */
    private fun buildFromFile(item: PlanItem, autoAcceptEdits: Boolean) {
        selectMode(PermissionMode.fromCli(if (autoAcceptEdits) "acceptEdits" else "default"))
        background {
            val path = planFile(item).path
            ide.saveAndReadFile(path) {
                val text = "${item.title}\n\n$BUILD_PLAN_MESSAGE"
                val attachments = listOf(FileAttachment(state.newKey(), path))
                if (state.busy) state.queued += QueuedMessage(state.newKey(), text, attachments) else sendMessage(text, attachments)
            }
        }
    }

    override fun revisePlan(item: PlanItem) {
        if (item.outcome != null) return
        notifier.clear()
        reducer.answeredPlan(item, "Keep planning · send your feedback below", building = false)
        // Still buildable, from its file.
        offerPlan(item)
        state.focusRequests++
        toCli { session.answerPermission(item.requestId, false, item.input, denyMessage = REVISE_PLAN_MESSAGE) }
    }

    override fun openReview() = reviews.openTab(focus = true)

    override fun showCommand(item: ToolItem) {
        item.expanded = true
        state.scrollTo = item.key
    }

    /** Opens or closes the activity strip (Agent Chat: Toggle Activity). */
    fun toggleActivity() {
        state.activityExpanded = !state.activityExpanded
    }

    override fun stopBackground(task: BackgroundTask) {
        if (task.status == BackgroundStatus.Running) toCli { session.stopTask(task.id) }
    }

    override fun openBackgroundOutput(task: BackgroundTask) {
        task.outputFile?.let(ide::openFile)
    }

    override fun openChangedFile(file: FileReview) = reviews.openAt(file, file.hunks.firstOrNull()?.currentStart ?: 0)

    override fun acceptChanges(files: List<FileReview>) = reviews.acceptFiles(files)

    override fun rejectChanges(files: List<FileReview>) = reviews.rejectFiles(files)

    private fun resolvePlan(item: PlanItem) {
        val path = synchronized(writtenPlanRequests) { chatPlanFile }?.path ?: return
        plans.resolve(path)
        pendingPlanPaths -= path
    }

    /**
     * The chat's plan file: one per chat, named after its first plan (see [PlanFiles.fileFor]), so a revised plan
     * replaces the text instead of adding another file, also when the chat is reopened later. Each plan is written once,
     * when first opened, and only while it's the latest, so reopening an older card doesn't undo a newer plan or the
     * user's edits. Call off the EDT; it writes the file.
     */
    private fun planFile(item: PlanItem): File = synchronized(writtenPlanRequests) {
        val plans = state.items.filterIsInstance<PlanItem>()
        val file = chatPlanFile ?: PlanFiles.fileFor((plans.firstOrNull() ?: item).title).also { chatPlanFile = it }
        if (item == plans.lastOrNull() && writtenPlanRequests.add(item.requestId)) {
            file.parentFile.mkdirs()
            file.writeText(item.planText)
        }
        file
    }


    /** Ticks the plan to-do that a task Claude completed stands for, in the chat's plan file and its open tab. */
    private fun tickPlanTodo(subject: String) {
        // A reopened chat knows its plan file once a card is opened; until then it's named after the first plan.
        val file = synchronized(writtenPlanRequests) { chatPlanFile }
            ?: state.items.filterIsInstance<PlanItem>().firstOrNull()?.let { PlanFiles.fileFor(it.title) }?.takeIf { it.isFile }
            ?: return
        ide.editFile(file.path, "Tick Plan To-do") { text ->
            TaskLists.match(TaskLists.tasks(text), subject)?.let { TaskLists.complete(text, it) } ?: text
        }
    }

    // ---- Threading ------------------------------------------------------------------------------------------------

    /** Runs slow work (files, history, CLI lookups) on a pooled thread and reports failures in the conversation. */
    private fun background(action: () -> Unit) = runReporting({ ApplicationManager.getApplication().executeOnPooledThread(it) }, action)

    /**
     * Talks to the CLI off the EDT, one request at a time in the order asked, so e.g. a model switch reaches the CLI
     * before the message sent right after it.
     */
    private fun toCli(action: () -> Unit) = runReporting({ cliRequests.execute(it) }, action)

    private fun runReporting(executor: (Runnable) -> Unit, action: () -> Unit) {
        executor {
            try {
                action()
            } catch (e: SignInRequired) {
                // As with Claude's "Not logged in" reply: the sign-in card, which sends the message again.
                LOG.info("${backend.displayName} isn't signed in")
                onEdt {
                    reducer.apply(AgentEvent.ReplyFailed(e.message.orEmpty(), "authentication_failed", authRequired = true))
                    reducer.endTurn()
                }
            } catch (e: Exception) {
                LOG.warn("${backend.displayName} request failed", e)
                onEdt {
                    reducer.endTurn()
                    reducer.addNotice(e.message ?: e.toString(), isError = true)
                }
            }
        }
    }

    private fun onEdt(action: () -> Unit) =
        ApplicationManager.getApplication().invokeLater(action, ModalityState.any()) { disposed }

    override fun dispose() {
        disposed = true
        voice.cancel()
        sideRuns.values.forEach { it.cancel() }
        notifier.clear()
        flushTimer.stop()
        pendingPlanPaths.forEach(plans::resolve)
    }

    private companion object {
        /** Sign-in in the browser is watched for 5 minutes. */
        const val MCP_WATCH_SECONDS = 3L
        const val MCP_WATCH_TRIES = 100
        val LOG = logger<ChatPanel>()
        const val STREAM_FLUSH_MS = 50
        val READ_TOOLS = setOf("Read", "Glob", "Grep", "LS", "NotebookRead")
        const val DEV_AUTO_PROMPT = "agentchat.dev.autoPrompt"
        const val DEV_AUTO_MODE = "agentchat.dev.autoMode"
        const val DEV_AUTO_ATTACH = "agentchat.dev.autoAttach"
        const val DEV_AUTO_RESUME = "agentchat.dev.autoResume"
        const val DEV_AUTO_STEPS = "agentchat.dev.autoSteps"

        /** The agent new chats use, until chats have an agent picker (`./gradlew runIde -Pagent=cursor`). */
        const val DEV_AGENT = "agentchat.dev.agent"
        val devAutoPromptSent = java.util.concurrent.atomic.AtomicBoolean(false)
        val FILE_EDITING_TOOLS = setOf("Edit", "MultiEdit", "Write", "NotebookEdit")
        val MODEL_COMMAND = Regex("""/model\s+(\S+)""")

        /** A file's text before an edit; [text] is null when the edit created the file. */
        class Baseline(val text: String?)

        /** The baseline from an edit's `tool_use_result`, or null if the CLI didn't report one (e.g. NotebookEdit). */
        fun baselineOf(result: JsonObject?): Baseline? {
            if (result == null) return null
            if (result.get("type")?.takeIf { it.isJsonPrimitive }?.asString == "create") return Baseline(null)
            return result.get("originalFile")?.takeIf { it.isJsonPrimitive }?.asString?.let(::Baseline)
        }

        const val REVISE_PLAN_MESSAGE =
            "The user wants to revise the plan before building. Stop and wait for their feedback; " +
                "don't present the plan again until they reply."

        const val ASK = "ask"

        const val COMPACT = "/compact"
        private const val SIDE_QUESTION_FAILED = "Couldn't answer the side question"

        /** Tools that change files or run commands: declined in Ask mode when the CLI asks to run them. */
        val ASK_MODE_DECLINED = setOf("Edit", "MultiEdit", "Write", "NotebookEdit", "Bash", "PowerShell")

        /** Sent with each message in Ask mode. */
        const val ASK_MODE_NOTE =
            "(Ask mode: answer my question. You may read and search the code, but don't edit files or run commands " +
                "that change anything. If changes are needed, describe them.)"

        const val ASK_MODE_DENIAL =
            "The chat is in Ask mode, which is read-only: don't edit files or run commands. Answer from what you can " +
                "read, and describe any changes instead of making them."

        /** Cursor's request when a plan is built from its file. */
        const val BUILD_PLAN_MESSAGE =
            "Implement the plan as specified, it is attached for your reference. Do NOT edit the plan file itself."

        /** Permission update that switches the session to accept edits, sent with "Build". */
        val ACCEPT_EDITS_FOR_SESSION = JsonObject().apply {
            addProperty("type", "setMode")
            addProperty("mode", "acceptEdits")
            addProperty("destination", "session")
        }
    }
}

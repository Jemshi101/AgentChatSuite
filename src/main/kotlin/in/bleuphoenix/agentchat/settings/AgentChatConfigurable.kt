package `in`.bleuphoenix.agentchat.settings

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.util.ExecUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.dsl.builder.AlignX
import `in`.bleuphoenix.agentchat.ui.compose.ChatAppearance
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.rows
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.ui.dsl.builder.Panel
import com.intellij.openapi.ide.CopyPasteManager
import java.awt.datatransfer.StringSelection
import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import `in`.bleuphoenix.agentchat.backends.AgentBackends
import `in`.bleuphoenix.agentchat.backends.AgentInstaller
import `in`.bleuphoenix.agentchat.cli.ClaudeBackend
import `in`.bleuphoenix.agentchat.cli.CliCatalog
import `in`.bleuphoenix.agentchat.cli.Effort
import `in`.bleuphoenix.agentchat.ui.ChatNotifier
import `in`.bleuphoenix.agentchat.voice.VoiceEngine
import `in`.bleuphoenix.agentchat.voice.Whisper
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.util.io.HttpRequests
import java.io.File

/** Settings → Tools → Agent Chat Suite. */
class AgentChatConfigurable : BoundConfigurable("Agent Chat Suite") {

    private val options = AgentChatSettings.options
    private lateinit var whisperField: TextFieldWithBrowseButton
    private lateinit var modelBox: javax.swing.JComboBox<Whisper.Model>
    private lateinit var whisperStatus: JBLabel

    override fun createPanel(): DialogPanel = panel {
        group("Agents") {
            row {
                comment(
                    "Agent Chat Suite runs the agent CLIs installed on this computer. Leave a path empty to find the CLI " +
                        "automatically; Check runs it, Install runs its installer.",
                )
            }
            AgentBackends.ALL.forEach { agent -> agentRows(agent) }
        }
        group("New Chats") {
            row("Agent:") {
                comboBox(listOf<AgentBackend?>(null) + AgentBackends.ALL, textListCellRenderer { it?.displayName ?: "First installed agent" })
                    .bindItem({ options.agent?.let(AgentBackends::byId) }, { options.agent = it?.id })
                    .comment(
                        "First installed agent uses Claude Code, Cursor, Antigravity, OpenAI Codex or GitHub Copilot, in " +
                            "that order, whichever is installed. Each chat can switch agents under its message box until it starts.",
                    )
            }
            row("Permission mode:") {
                comboBox(PermissionMode.CHOICES, textListCellRenderer { it?.label })
                    .bindItem(
                        { PermissionMode.fromCli(options.permissionMode ?: AgentChatSettings.DEFAULT_PERMISSION_MODE) },
                        { options.permissionMode = it?.id },
                    )
                    .comment("Can still be changed per chat from the selector under the message box, or with Shift+Tab.")
            }
            row {
                checkBox("Run read-only commands inside the project without asking")
                    .bindSelected({ options.autoApproveReads }, { options.autoApproveReads = it })
                    .comment(
                        "Reading files, and commands like <code>grep</code>, <code>sed -n</code>, <code>cat</code>, " +
                            "<code>ls</code>, <code>find</code> and <code>git log</code>, when every file they read is in the " +
                            "project. Reading elsewhere, writing, or running other programs still asks.",
                    )
            }
            row {
                checkBox("Run tests and code analysis without asking")
                    .bindSelected({ options.autoApproveTests }, { options.autoApproveTests = it })
                    .comment(
                        "Gradle test, check and lint tasks, <code>flutter test</code> and <code>analyze</code>, " +
                            "<code>npm test</code>, <code>pytest</code>, <code>go test</code>, <code>cargo test</code> and the " +
                            "like. Tests run the project's own code.",
                    )
            }
            row {
                checkBox("Name chats after what they're about")
                    .bindSelected({ options.nameChats }, { options.nameChats = it })
                    .comment(
                        "The tab takes the agent's name for the chat. Agents that don't name chats (Claude Code, GitHub " +
                            "Copilot) are asked for one after the first reply: a short extra request.",
                    )
            }
            row {
                checkBox("Use Cursor's commands")
                    .bindSelected({ options.syncCursorCommands }, { options.syncCursorCommands = it })
                    .comment(
                        "Commands added in Cursor (<code>~/.cursor/commands</code>) are copied to Claude Code's, so they're " +
                            "under / here and in claude, and to Antigravity's global workflows when it's installed.",
                    )
            }
            row { comment("Changes apply to chats started after saving.") }
        }
        group("Claude Code") {
            row("Model:") {
                // The CLI's own list once a chat has read it; any alias or full model name can be typed too.
                val models = CliCatalog.knownModels()
                val names = models.associate { it.value to it.displayName }
                comboBox(listOf(CliCatalog.DEFAULT) + models.map { it.value }.filter { it != CliCatalog.DEFAULT }, textListCellRenderer { value ->
                    value?.let { v -> names[v]?.let { "$it ($v)" } ?: v }
                })
                    .applyToComponent { isEditable = true }
                    .bindItem(
                        { options.model ?: CliCatalog.DEFAULT },
                        { options.model = it?.trim()?.takeUnless { value -> value.isEmpty() || value == CliCatalog.DEFAULT } },
                    )
                    .comment(
                        "Also set from the model picker under the message box, which switches the open chat too. " +
                            "An alias such as opus or haiku, or a full model name.",
                    )
            }
            row("Effort:") {
                comboBox(listOf<String?>(null) + Effort.LEVELS, textListCellRenderer { Effort.label(it) })
                    .bindItem({ options.effort }, { options.effort = it })
                    .comment(
                        "How much Claude thinks before answering: higher handles harder problems but is slower and uses " +
                            "more of your plan. Also set from the picker under the message box. Models offer the levels " +
                            "they support. The other agents' models and effort are picked in the chat.",
                    )
            }
            row("Instruction files:") {
                textField()
                    .bindText({ options.instructionFiles.orEmpty() }, { options.instructionFiles = it.trim().ifEmpty { null } })
                    .align(AlignX.FILL)
                    .comment(
                        "Project guides Claude gets instead of CLAUDE.md, e.g. <code>agent.md, spec.md</code>. Each is looked " +
                            "up in the project folder, then its parents up to the repository root. When any is found, no " +
                            "CLAUDE.md is loaded (the project's or its parents'). Empty uses CLAUDE.md as usual.",
                    )
            }
            row("Add to system prompt:") {
                textArea()
                    .rows(3)
                    .align(AlignX.FILL)
                    .bindText({ options.systemPromptAppend.orEmpty() }, { options.systemPromptAppend = it.trim().ifEmpty { null } })
                    .comment(
                        "Your own instructions for every chat, e.g. <code>Answer in British English.</code> or " +
                            "<code>Run the unit tests after changing code.</code> For project rules, CLAUDE.md is better.",
                    )
            }
            row("Turn limit:") {
                intTextField(0..1000)
                    .columns(6)
                    .bindIntText({ options.maxTurns }, { options.maxTurns = it })
                    .comment(
                        "The most steps the agent takes for one message (each reply, with the tools it runs) before it stops " +
                            "and waits for you. 0 for no limit.",
                    )
            }
            row("Compact the conversation at:") {
                comboBox(COMPACT_WINDOWS, textListCellRenderer { it?.let(::compactWindowLabel) })
                    .bindItem({ options.autoCompactWindow.takeIf { it in COMPACT_WINDOWS } ?: 0 }, { options.autoCompactWindow = it ?: 0 })
                    .comment(
                        "When Claude Code replaces a long chat with a summary. Auto lets it choose for the model, often " +
                            "200k–600k tokens; a fixed size compacts sooner but more often. Chats started after Apply use " +
                            "it. Any chat can also be compacted from the context ring under the message box.",
                    )
            }
            row {
                checkBox("Bold the key points in replies and plans")
                    .bindSelected({ options.emphasisInReplies }, { options.emphasisInReplies = it })
                    .comment("The agent puts conclusions, files to change and risks in bold, so they're easy to skim.")
            }
            row {
                checkBox("End plans with a to-do list")
                    .bindSelected({ options.todosInPlans }, { options.todosInPlans = it })
                    .comment("The Plan tab shows it as a to-do card: tick steps off or add new ones.")
            }
            row {
                checkBox("Include a flow diagram in plans")
                    .bindSelected({ options.diagramsInPlans }, { options.diagramsInPlans = it })
                    .comment("The agent adds a Mermaid flowchart to each plan; the Plan tab draws it.")
            }
            row {
                checkBox("Task list")
                    .bindSelected({ options.taskList }, { options.taskList = it })
                    .comment("Lets Claude keep a to-do list for longer tasks, shown above the message box.")
            }
        }
        group("Appearance") {
            row("Chat text size:") {
                comboBox(ChatAppearance.FONT_PERCENTS, textListCellRenderer { it?.let { percent -> "$percent%" } })
                    .bindItem(
                        { options.chatFontPercent.takeIf { it in ChatAppearance.FONT_PERCENTS } ?: 100 },
                        { percent -> (percent ?: 100).let { options.chatFontPercent = it; ChatAppearance.fontPercent = it } },
                    )
                    .comment("Of the IDE's text size, for messages, code and the message box. Open chats change at once.")
            }
        }
        group("Voice Input") {
            row("Speech to text:") {
                comboBox(VoiceEngine.entries, textListCellRenderer { it?.label })
                    .bindItem({ VoiceEngine.of(options.voiceInput) }, { options.voiceInput = (it ?: VoiceEngine.AUTO).id })
                    .comment(
                        "The mic button next to the send button. Local Whisper records and transcribes on this computer; " +
                            "nothing is sent anywhere. System dictation is macOS Dictation (turn it on in System Settings → " +
                            "Keyboard) or Windows voice typing.",
                    )
            }
            row("whisper-cli:") {
                whisperField = textFieldWithBrowseButton(
                    FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor().withTitle("Select whisper-cli"),
                )
                    .bindText({ options.whisperPath.orEmpty() }, { options.whisperPath = it.trim().ifEmpty { null } })
                    .align(AlignX.FILL)
                    .comment("Leave empty to find it on the PATH or in Homebrew. Install with <code>brew install whisper-cpp</code>.")
                    .component
                (whisperField.textField as? JBTextField)?.emptyText?.text = Whisper.findExecutable(null)?.path ?: "Not installed"
            }
            row("Whisper model:") {
                modelBox = comboBox(Whisper.MODELS, textListCellRenderer { it?.label })
                    .bindItem(
                        { Whisper.MODELS.firstOrNull { it.name == options.whisperModel } ?: Whisper.MODELS.first() },
                        { options.whisperModel = (it ?: Whisper.MODELS.first()).name },
                    )
                    .component
                modelBox.addActionListener { updateWhisperStatus() }
                button("Download") { downloadModel() }
            }
            row { whisperStatus = cell(JBLabel()).component }
        }
        group("Notifications") {
            row {
                checkBox("When the agent finishes")
                    .bindSelected({ options.notifyFinished }, { options.notifyFinished = it })
                    .comment("Not for turns under ${ChatNotifier.MIN_SECONDS.toInt()} seconds, or when a queued message runs next.")
            }
            row {
                checkBox("When the agent needs permission, asks a question, or has a plan ready")
                    .bindSelected({ options.notifyNeedsYou }, { options.notifyNeedsYou = it })
            }
            row {
                checkBox("Only when I'm not looking at that chat")
                    .bindSelected({ options.notifyOnlyWhenAway }, { options.notifyOnlyWhenAway = it })
                    .comment("Android Studio is in the background, the Agent Chat window is closed, or another chat tab is open.")
            }
            row {
                checkBox("Play a sound")
                    .bindSelected({ options.notifySound }, { options.notifySound = it })
            }
            row {
                comment(
                    "In the background, Android Studio shows them in the system's notification center. Settings → " +
                        "Appearance &amp; Behavior → Notifications sets how each kind is shown.",
                )
            }
        }
        group("Shortcuts") {
            SHORTCUTS.forEach { (actionId, label) ->
                row("$label:") {
                    label(KeymapUtil.getFirstKeyboardShortcutText(actionId).ifEmpty { "none" })
                }
            }
            row { comment("Change them in Settings → Keymap (search for \"Agent\").") }
        }
    }.also { updateWhisperStatus() }

    private fun selectedModel(): Whisper.Model = modelBox.selectedItem as? Whisper.Model ?: Whisper.MODELS.first()

    /** Says whether whisper-cli and the chosen model are there. */
    private fun updateWhisperStatus() {
        val model = selectedModel()
        val found = Whisper.findModel(model.name)
        val executable = Whisper.findExecutable(whisperField.text.trim().ifEmpty { null })
        whisperStatus.text = listOf(
            executable?.let { "whisper-cli found" } ?: "whisper-cli not found",
            found?.let { "${model.name} model ready" } ?: "${model.name} model not downloaded",
        ).joinToString(" · ")
    }

    /** Downloads the chosen model from whisper.cpp's Hugging Face page into the IDE's system folder. */
    private fun downloadModel() {
        val model = selectedModel()
        val target = File(Whisper.modelDir(), model.fileName)
        val partial = File(Whisper.modelDir(), model.fileName + ".part")
        ProgressManager.getInstance().run(object : Task.Modal(null, "Downloading Whisper ${model.name}", true) {
            override fun run(indicator: ProgressIndicator) {
                Whisper.modelDir().mkdirs()
                HttpRequests.request(model.url).saveToFile(partial, indicator)
                if (!partial.renameTo(target)) error("Couldn't save ${target.path}")
            }

            override fun onThrowable(error: Throwable) {
                partial.delete()
                whisperStatus.text = "Download failed: ${error.message}"
            }

            override fun onCancel() {
                partial.delete()
            }

            override fun onFinished() {
                if (target.isFile) updateWhisperStatus()
            }
        })
    }

    /**
     * [agent]'s rows: its CLI's path (empty: found automatically, shown greyed in the field), Check, Install when the
     * plugin can install it here, and what was found.
     */
    private fun Panel.agentRows(agent: AgentBackend) {
        lateinit var field: TextFieldWithBrowseButton
        lateinit var status: JBLabel
        row("${agent.displayName}:") {
            field = textFieldWithBrowseButton(
                FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor().withTitle("Select the ${agent.displayName} Executable"),
            )
                .bindText({ savedPath(agent) }, { setPath(agent, it.trim().ifEmpty { null }) })
                .align(AlignX.FILL)
                .component
            button("Check") { check(agent, field, status) }
            if (AgentInstaller.command(agent) != null) {
                button("Install…") { AgentInstaller.install(null, agent) { lookUp(agent, field, status) } }
            }
        }
        row("") {
            status = cell(JBLabel("Looking for it…").apply { setCopyable(true) }).component
            AgentInstaller.command(agent)?.let { command ->
                link("Copy install command") { CopyPasteManager.getInstance().setContents(StringSelection(command)) }
                    .applyToComponent { toolTipText = command }
            }
        }
        lookUp(agent, field, status)
    }

    private fun savedPath(agent: AgentBackend): String =
        if (agent === ClaudeBackend) options.cliPath.orEmpty() else options.agentPaths[agent.id].orEmpty()

    private fun setPath(agent: AgentBackend, path: String?) {
        if (agent === ClaudeBackend) {
            options.cliPath = path
        } else {
            // A new map, so the change is saved.
            options.agentPaths = options.agentPaths.toMutableMap().apply { if (path == null) remove(agent.id) else put(agent.id, path) }
        }
    }

    /** Where [agent]'s CLI is found automatically, shown in the empty field, and whether it's installed. */
    private fun lookUp(agent: AgentBackend, field: TextFieldWithBrowseButton, status: JBLabel) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val found = agent.findExecutable()
            val configured = savedPath(agent).takeIf { it.isNotBlank() }
            val text = when {
                configured != null && !File(expandHome(configured)).canExecute() -> "Not found at the path above."
                configured != null -> "Uses the path above."
                found != null -> "Installed: $found"
                else -> "Not installed. ${agent.installHint}" +
                    (AgentInstaller.command(agent)?.let { " Install… runs: $it" } ?: "")
            }
            later {
                (field.textField as? JBTextField)?.emptyText?.text = found ?: "Not found"
                status.text = text
            }
        }
    }

    /** Runs [agent]'s CLI with `--version`, at the path as typed (not saved yet) or found automatically. */
    private fun check(agent: AgentBackend, field: TextFieldWithBrowseButton, status: JBLabel) {
        val typed = field.text.trim().ifEmpty { null }
        status.text = "Checking…"
        ApplicationManager.getApplication().executeOnPooledThread {
            val message = try {
                val executable = if (typed != null) expandHome(typed).takeIf { File(it).canExecute() } else agent.findExecutable()
                if (executable == null) {
                    if (typed != null) "Not found or not executable: $typed" else "Couldn't find ${agent.displayName} automatically. ${agent.installHint}"
                } else {
                    val output = ExecUtil.execAndGetOutput(
                        GeneralCommandLine(executable, "--version")
                            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE),
                        TEST_TIMEOUT_MS,
                    )
                    val version = output.stdout.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                    if (output.exitCode == 0) "Works: $executable ($version)"
                    else "$executable exited with ${output.exitCode}: ${output.stderr.trim().take(200)}"
                }
            } catch (e: Exception) {
                "Failed: ${e.message}"
            }
            later { status.text = message }
        }
    }

    private fun expandHome(path: String) = path.replaceFirst("~", System.getProperty("user.home"))

    /** On the EDT while the settings dialog, which is modal, is open. */
    private fun later(action: () -> Unit) = ApplicationManager.getApplication().invokeLater(action, ModalityState.any())

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000
        val SHORTCUTS = listOf(
            "AgentChat.FocusChat" to "Focus Agent Chat",
            "AgentChat.InlineEdit" to "Edit with Agent",
            "AgentChat.ToggleActivity" to "Toggle Agent Chat Activity",
        )

        /** Auto-compact windows offered, in tokens; 0 is the CLI's own choice. */
        val COMPACT_WINDOWS = listOf(0, 200_000, 300_000, 400_000, 500_000)

        fun compactWindowLabel(tokens: Int) = if (tokens == 0) "Auto (recommended)" else "${tokens / 1000}k tokens"
    }
}

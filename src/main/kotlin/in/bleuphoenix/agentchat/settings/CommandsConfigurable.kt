package `in`.bleuphoenix.agentchat.settings

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.JBColor
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.table.TableView
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.ListTableModel
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.CommandFolders
import `in`.bleuphoenix.agentchat.backends.AgentBackends
import `in`.bleuphoenix.agentchat.cli.ClaudeBackend
import `in`.bleuphoenix.agentchat.cli.CliCatalog
import `in`.bleuphoenix.agentchat.cli.CustomCommand
import `in`.bleuphoenix.agentchat.cli.CustomCommands
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.JComponent

/**
 * Settings → Tools → Agent Chat Suite → Commands: the custom slash commands an agent finds for this project and for
 * all projects, to add, change or remove. The agent selector switches between agents' folders ([CommandFolders]);
 * [claudeUserDir] is Claude Code's (tests use their own). Saved as soon as a dialog closes, so there's nothing to apply.
 */
class CommandsConfigurable internal constructor(private val project: Project, private val claudeUserDir: File) : Configurable {

    constructor(project: Project) : this(project, CustomCommands.userDir())

    private val workDir: String? = project.basePath

    /** The agent whose commands are shown: the one new chats use, at first. */
    private var agent: AgentBackend = AgentBackends.byId(AgentChatSettings.options.agent)
    private val folders: CommandFolders? get() = agent.commandFolders
    private val userDir: File get() = if (agent === ClaudeBackend) claudeUserDir else folders?.userDir?.invoke() ?: claudeUserDir
    private val projectSubdir: String get() = folders?.projectSubdir ?: CustomCommands.CLAUDE_PROJECT_DIR
    private val note = JBLabel()

    private val model = ListTableModel<CustomCommand>(
        column("Command") { "/" + it.name },
        column("For") { it.scope.label },
        column("Description") { it.summary },
    )
    private val table = TableView(model)
    private val message = JBLabel()

    override fun getDisplayName() = "Commands"

    override fun createComponent(): JComponent {
        table.setShowGrid(false)
        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) table.selectedObject?.let(::edit)
            }
        })
        val decorated = ToolbarDecorator.createDecorator(table)
            .setAddAction { add() }
            .setEditAction { table.selectedObject?.let(::edit) }
            .setRemoveAction { table.selectedObject?.let(::remove) }
            .addExtraAction(object : DumbAwareAction("Open in Editor", "Open the command's file in the editor", AllIcons.Actions.EditSource) {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun update(e: AnActionEvent) {
                    e.presentation.isEnabled = table.selectedObject?.file != null
                }
                override fun actionPerformed(e: AnActionEvent) {
                    table.selectedObject?.file?.let { openInEditor(project, it, message) }
                }
            })
            .createPanel()
        val agents = ComboBox(AgentBackends.ALL.toTypedArray()).apply {
            renderer = textListCellRenderer { it?.displayName }
            selectedItem = agent
            addActionListener { (selectedItem as? AgentBackend)?.let(::showAgent) }
        }
        showAgent(agent)
        return panel {
            row("Agent:") { cell(agents) }
            row { cell(decorated).align(Align.FILL) }.resizableRow()
            row { cell(message) }
            row { cell(note).align(Align.FILL) }
        }
    }

    private fun showAgent(backend: AgentBackend) {
        agent = backend
        message.text = ""
        table.isEnabled = folders != null
        note.foreground = JBColor.GRAY
        note.text = "<html>" + if (folders == null) {
            "${backend.displayName} keeps no command files to edit here: its / commands are its own and its skills."
        } else {
            "Type / in the chat to run one; what you type after it is passed on. This project's commands are in " +
                "<code>$projectSubdir</code>, yours for all projects in <code>${userDir.path.replace(System.getProperty("user.home"), "~")}</code>. " +
                "New chats see changes."
        } + "</html>"
        reload()
    }

    override fun isModified() = false

    override fun apply() = Unit

    private fun reload() {
        val selected = table.selectedObject?.let { it.name to it.scope }
        model.items = if (folders == null) emptyList() else CustomCommands.read(workDir, userDir, projectSubdir)
        model.items.indexOfFirst { (it.name to it.scope) == selected }.takeIf { it >= 0 }?.let { table.selectionModel.setSelectionInterval(it, it) }
    }

    private fun taken() = model.items.map { it.name to it.scope }.toSet()

    private fun add() {
        if (folders == null) return
        val dialog = CommandDialog(project, null, taken(), hasProject = workDir != null)
        if (dialog.showAndGet()) dialog.result?.let { save(it, null) }
    }

    private fun edit(command: CustomCommand) {
        val dialog = CommandDialog(project, command, taken(), hasProject = workDir != null)
        if (dialog.showAndGet()) dialog.result?.let { save(it, command) }
    }

    private fun save(command: CustomCommand, replacing: CustomCommand?) = change("Saved /${command.name}.") {
        CustomCommands.save(command, replacing, workDir, userDir, projectSubdir)
    }

    private fun remove(command: CustomCommand) {
        val answer = Messages.showYesNoDialog(
            table,
            "Delete /${command.name} (${command.scope.label.lowercase()})?\n${command.file?.path.orEmpty()}",
            "Delete Command",
            null,
        )
        if (answer == Messages.YES) change("Deleted /${command.name}.") { CustomCommands.delete(command, workDir, userDir, projectSubdir) }
    }

    private fun change(done: String, work: () -> Unit) {
        val error = runCatching(work).exceptionOrNull()
        message.text = error?.let { "Failed: ${it.message}" } ?: done
        message.foreground = if (error != null) JBColor.RED else JBColor.foreground()
        // The / list caches the project's commands; reading them again picks up the change.
        workDir?.let(CliCatalog::forget)
        reload()
    }

    private companion object {
        fun column(name: String, value: (CustomCommand) -> String) = object : ColumnInfo<CustomCommand, String>(name) {
            override fun valueOf(item: CustomCommand) = value(item)
        }
    }
}

/** Opens [file] in the editor; it shows once Settings closes, as [message] says. */
internal fun openInEditor(project: Project, file: File, message: JBLabel) {
    val virtual = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
    if (virtual == null) {
        message.text = "Couldn't open ${file.path}"
        message.foreground = JBColor.RED
        return
    }
    FileEditorManager.getInstance(project).openFile(virtual, true)
    message.text = "Opened ${file.name} in the editor; close Settings to see it."
    message.foreground = JBColor.foreground()
}

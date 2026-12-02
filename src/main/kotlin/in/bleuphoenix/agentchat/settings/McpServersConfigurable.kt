package `in`.bleuphoenix.agentchat.settings

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.table.TableView
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.ListTableModel
import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.McpServer
import `in`.bleuphoenix.agentchat.agent.McpStore
import `in`.bleuphoenix.agentchat.backends.AgentBackends
import java.awt.Component
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JTable
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.TableCellRenderer

/**
 * Settings → Tools → Agent Chat Suite → MCP Servers: the servers an agent is configured with, for this project and all
 * projects, as in Cursor's MCP settings. The agent selector switches between Claude Code (changed with `claude mcp`)
 * and the others (their own config files). Changes are saved right away, so there's nothing to apply.
 */
class McpServersConfigurable(private val project: Project) : Configurable {

    private val workDir: String? = project.basePath
    private val statuses = mutableMapOf<String, String>()
    private var checking = false

    /** The agent whose servers are shown: the one new chats use, at first. */
    private var agent: AgentBackend = AgentBackends.byId(AgentChatSettings.options.agent)
    private val store: McpStore get() = agent.mcpStore

    /** A change, sign-in or sign-out is running. */
    private var busy = false

    private val model = ListTableModel<McpServer>(
        column("Name") { it.name },
        column("Scope") { store.scopeLabel(it.scope) },
        column("Type") { it.transport.label },
        column("URL or command") { it.target },
        object : ColumnInfo<McpServer, String>("Status") {
            override fun valueOf(item: McpServer) = statuses[item.name] ?: if (checking) "Checking…" else ""
            override fun getRenderer(item: McpServer): TableCellRenderer = StatusRenderer
        },
    )
    private val table = TableView(model)
    private val message = JBLabel()
    private val note = JBLabel()

    override fun getDisplayName() = "MCP Servers"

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
            .addExtraAction(object : DumbAwareAction("Check Status", "Connect to each server and report whether it works", AllIcons.Actions.Refresh) {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun update(e: AnActionEvent) {
                    e.presentation.isEnabled = store.checksStatus
                }
                override fun actionPerformed(e: AnActionEvent) = checkStatus()
            })
            .addExtraAction(object : DumbAwareAction("Sign In", "Sign in to the selected server with OAuth, in the browser", AllIcons.Actions.Execute) {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun update(e: AnActionEvent) {
                    e.presentation.isEnabled = !busy && store.oauth && table.selectedObject?.canSignIn == true
                }
                override fun actionPerformed(e: AnActionEvent) {
                    table.selectedObject?.let(::signIn)
                }
            })
            .addExtraAction(object : DumbAwareAction("Sign Out", "Forget the selected server's OAuth sign-in", AllIcons.Actions.Exit) {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun update(e: AnActionEvent) {
                    e.presentation.isEnabled = !busy && store.oauth && table.selectedObject?.canSignIn == true
                }
                override fun actionPerformed(e: AnActionEvent) {
                    table.selectedObject?.let(::signOut)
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

    override fun isModified() = false

    override fun apply() = Unit

    private fun showAgent(backend: AgentBackend) {
        agent = backend
        statuses.clear()
        message.text = ""
        note.text = "<html>${store.note}</html>"
        note.foreground = JBColor.GRAY
        reload()
        if (store.checksStatus) checkStatus() else model.fireTableDataChanged()
    }

    private fun reload() {
        val selected = table.selectedObject?.let { it.name to it.scope }
        model.items = store.read(workDir)
        model.items.indexOfFirst { (it.name to it.scope) == selected }.takeIf { it >= 0 }?.let { table.selectionModel.setSelectionInterval(it, it) }
    }

    private fun taken() = model.items.map { it.name to it.scope }.toSet()

    private fun add() {
        val dialog = McpServerDialog(project, null, taken(), store)
        if (dialog.showAndGet()) dialog.result?.let { save(it, dialog.key, null, dialog.clientSecret) }
    }

    private fun edit(server: McpServer) {
        val dialog = McpServerDialog(project, server, taken(), store)
        if (dialog.showAndGet()) dialog.result?.let { save(it, dialog.key, server, dialog.clientSecret) }
    }

    private fun signIn(server: McpServer) =
        inBackground("Finish signing in to ${server.name} in your browser…") { it.signIn(workDir, server) }

    private fun signOut(server: McpServer) =
        inBackground("Signing out of ${server.name}…") { it.signOut(workDir, server) }

    private fun remove(server: McpServer) {
        val answer = Messages.showYesNoDialog(table, "Remove ${server.name} (${store.scopeLabel(server.scope).lowercase()})?", "Remove MCP Server", null)
        if (answer != Messages.YES) return
        inBackground("Removing ${server.name}…") { it.remove(workDir, server) }
    }

    private fun save(server: McpServer, key: String?, replacing: McpServer?, clientSecret: String?) =
        inBackground("Saving ${server.name}…") { it.save(workDir, server, replacing, key, clientSecret) }

    /** Runs [work] on [store] off the EDT; it returns an error to show, or null. */
    private fun inBackground(label: String, work: (McpStore) -> String?) {
        busy = true
        message.foreground = JBColor.foreground()
        message.text = label
        val target = store
        ApplicationManager.getApplication().executeOnPooledThread {
            val error = runCatching { work(target) }.getOrElse { it.message ?: it.toString() }
            onEdt {
                busy = false
                message.text = error?.let { "Failed: $it" }.orEmpty()
                message.foreground = if (error != null) JBColor.RED else JBColor.foreground()
                if (target !== store) return@onEdt
                reload()
                if (error == null && store.checksStatus) checkStatus()
            }
        }
    }

    private fun checkStatus() {
        if (checking || !store.checksStatus) return
        checking = true
        statuses.clear()
        model.fireTableDataChanged()
        val target = store
        ApplicationManager.getApplication().executeOnPooledThread {
            val found = target.statuses(workDir)
            onEdt {
                checking = false
                if (target === store) statuses.putAll(found)
                model.fireTableDataChanged()
            }
        }
    }

    // The settings dialog is modal, so updates must be allowed to run while it's open.
    private fun onEdt(block: () -> Unit) = ApplicationManager.getApplication().invokeLater(block, ModalityState.any())

    private object StatusRenderer : DefaultTableCellRenderer() {
        private fun readResolve(): Any = StatusRenderer

        override fun getTableCellRendererComponent(table: JTable, value: Any?, selected: Boolean, focused: Boolean, row: Int, column: Int): Component {
            super.getTableCellRendererComponent(table, value, selected, focused, row, column)
            val text = value as? String ?: ""
            if (!selected) {
                foreground = when {
                    text.startsWith("Connected") -> JBColor(0x2E7D32, 0x6BC46D)
                    text.startsWith("Failed") -> JBColor.RED
                    text.isEmpty() || text == "Checking…" -> JBColor.GRAY
                    else -> JBColor(0xA15C00, 0xE5A84B)
                }
            }
            return this
        }
    }

    private companion object {
        fun column(name: String, value: (McpServer) -> String) = object : ColumnInfo<McpServer, String>(name) {
            override fun valueOf(item: McpServer) = value(item)
        }
    }
}

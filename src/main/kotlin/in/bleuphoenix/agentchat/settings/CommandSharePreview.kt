package `in`.bleuphoenix.agentchat.settings

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import `in`.bleuphoenix.agentchat.settings.CommandShare.Direction
import `in`.bleuphoenix.agentchat.settings.CommandShare.Entry
import `in`.bleuphoenix.agentchat.settings.CommandShare.Status
import javax.swing.JComponent

/**
 * What an export or import would copy, by agent: new commands ticked, changed ones not (with which side is newer and
 * a diff), unchanged ones listed greyed. [selected] are the ticked ones once OK is pressed.
 */
class CommandSharePreview(
    private val project: Project,
    private val entries: List<Entry>,
    private val direction: Direction,
    folder: String,
) : DialogWrapper(project, true) {

    private val boxes = mutableMapOf<Entry, JBCheckBox>()
    private val here = "this machine"
    private val there = "the folder"

    init {
        title = if (direction == Direction.EXPORT) "Export Commands to $folder" else "Import Commands from $folder"
        setOKButtonText(if (direction == Direction.EXPORT) "Export" else "Import")
        init()
    }

    val selected: List<Entry> get() = entries.filter { boxes[it]?.isSelected == true }

    override fun createCenterPanel(): JComponent {
        val content = panel {
            row {
                comment(
                    "Ticked commands are copied ${if (direction == Direction.EXPORT) "to the folder" else "to this machine"}, " +
                        "replacing a changed one there. Nothing is deleted on either side.",
                )
            }
            entries.groupBy { it.agent }.forEach { (agent, agentEntries) ->
                group(agent.displayName) {
                    agentEntries.sortedWith(compareBy({ it.status.ordinal }, { it.name.lowercase() })).forEach { entry ->
                        row {
                            val box = checkBox("/" + entry.name).component
                            box.isSelected = entry.status == Status.NEW
                            box.isEnabled = entry.status != Status.UNCHANGED
                            boxes[entry] = box
                            label(describe(entry)).applyToComponent { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }
                            if (entry.status == Status.CHANGED) link("Diff") { showDiff(entry) }
                        }
                    }
                }
            }
        }
        return JBScrollPane(content).apply {
            border = JBUI.Borders.empty()
            preferredSize = JBUI.size(560, 420)
        }
    }

    private fun describe(entry: Entry): String = when (entry.status) {
        Status.NEW -> "New"
        Status.UNCHANGED -> "Unchanged"
        Status.CHANGED -> {
            val sourceSide = if (direction == Direction.EXPORT) here else there
            val targetSide = if (direction == Direction.EXPORT) there else here
            "Changed · newer on ${if (entry.sourceNewer) sourceSide else targetSide}"
        }
    }

    private fun showDiff(entry: Entry) {
        val factory = DiffContentFactory.getInstance()
        // This machine on the left, the folder on the right, whichever way the copy goes.
        val (local, shared) = if (direction == Direction.EXPORT) entry.sourceText to entry.targetText else entry.targetText to entry.sourceText
        val request = SimpleDiffRequest(
            "/${entry.name} (${entry.agent.displayName})",
            factory.create(project, local),
            factory.create(project, shared),
            "This machine",
            "Folder",
        )
        DiffManager.getInstance().showDiff(project, request)
    }
}

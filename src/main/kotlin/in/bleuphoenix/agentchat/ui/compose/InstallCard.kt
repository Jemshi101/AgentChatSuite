package `in`.bleuphoenix.agentchat.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.bleuphoenix.agentchat.ui.ChatState
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/**
 * The chat's agent isn't installed: Install (runs its installer after asking) and Check again (after installing it
 * another way). When no agent is installed at all, every agent is offered, for a first setup.
 */
@Composable
fun InstallCard(state: ChatState, actions: ChatActions) {
    val colors = chatColors()
    val shape = RoundedCornerShape(10.dp)
    val noneInstalled = state.agents.isNotEmpty() && state.agents.all { it.first in state.notInstalled }
    val name = state.agents.firstOrNull { it.first == state.agent }?.second ?: "This agent"
    Column(
        Modifier.widthIn(max = 380.dp).fillMaxWidth()
            .clip(shape)
            .border(1.dp, colors.border, shape)
            .background(colors.subtleFill)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (noneInstalled) {
            Text("No coding agent is installed yet", fontWeight = FontWeight.SemiBold)
            Text(
                "Agent Chat Suite runs the agent CLIs on this computer. Install one to start; you'll sign in to it in the chat.",
                style = smallStyle(),
                color = colors.muted,
            )
            state.agents.forEach { (id, label) -> AgentInstallRow(state, actions, id, label) }
        } else {
            Text("$name isn't installed", fontWeight = FontWeight.SemiBold)
            Text(
                state.installHint.orEmpty() + " Or pick another agent under the message box.",
                style = smallStyle(),
                color = colors.muted,
            )
            state.installCommands[state.agent]?.let { command -> CommandBox(command, actions) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                InstallButton(state, actions, state.agent, "Install $name", primary = true)
                OutlinedButton(onClick = { actions.recheckAgents() }, enabled = state.installing == null) { Text("Check again") }
            }
        }
        if (noneInstalled) {
            OutlinedButton(onClick = { actions.recheckAgents() }, enabled = state.installing == null) { Text("Check again") }
        }
    }
}

/** The install command, to select or copy and run in a terminal instead of Install. */
@Composable
private fun CommandBox(command: String, actions: ChatActions) {
    val colors = chatColors()
    val shape = RoundedCornerShape(6.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(colors.background).border(1.dp, colors.border, shape)
            .padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SelectionContainer(Modifier.weight(1f)) { Text(command, style = monoStyle()) }
        Link("Copy", onClick = { actions.copyText(command) })
    }
}

/** One agent in the first-setup list: its name, Install, and its command to copy. */
@Composable
private fun AgentInstallRow(state: ChatState, actions: ChatActions, id: String, label: String) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            InstallButton(state, actions, id, "Install", primary = false)
        }
        state.installCommands[id]?.let { command -> CommandBox(command, actions) }
    }
}

/** Install, a spinner while that agent installs, or nothing where the plugin can't install it on this system. */
@Composable
private fun InstallButton(state: ChatState, actions: ChatActions, id: String, label: String, primary: Boolean) {
    val colors = chatColors()
    when {
        state.installing == id -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp)) { Spinner(colors.accent) }
            Text("Installing…", style = smallStyle(), color = colors.muted)
        }
        id !in state.installable -> Unit
        primary -> DefaultButton(onClick = { actions.installAgent(id) }, enabled = state.installing == null) { Text(label) }
        else -> OutlinedButton(onClick = { actions.installAgent(id) }, enabled = state.installing == null) { Text(label) }
    }
}

package `in`.bleuphoenix.agentchat.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bleuphoenix.agentchat.ui.SideQuestion
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer

/** A `/btw` question above the message box: its answer when it comes, Copy, and × to close it. */
@Composable
fun SideQuestionCard(question: SideQuestion, actions: ChatActions) {
    val colors = chatColors()
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, colors.accent.copy(alpha = 0.45f), shape)
            .background(colors.subtleFill)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("btw", style = smallStyle(), color = colors.accent, fontWeight = FontWeight.SemiBold)
            Text(question.question, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            question.answer?.let { answer -> ActionLink("Copy") { actions.copyText(answer) } }
            Box(
                Modifier
                    .size(18.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { actions.dismissSideQuestion(question) },
                contentAlignment = Alignment.Center,
            ) { CrossGlyph(colors.muted, Modifier.size(8.dp)) }
        }
        val answer = question.answer
        val error = question.error
        when {
            answer != null -> VerticallyScrollableContainer(modifier = Modifier.heightIn(max = 260.dp), scrollState = rememberScrollState()) {
                RichMarkdown(answer, actions::openLink, Modifier.padding(end = 10.dp), onCopy = actions::copyText)
            }
            error != null -> Text(error, color = colors.error)
            else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Spinner(colors.accent)
                Text("Answering…", color = colors.muted)
            }
        }
        Text("Not seen by the agent or kept in the chat", style = smallStyle(), color = colors.muted)
    }
}

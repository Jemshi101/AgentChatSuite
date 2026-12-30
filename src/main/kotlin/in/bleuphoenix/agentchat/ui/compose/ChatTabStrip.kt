package `in`.bleuphoenix.agentchat.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intellij.openapi.util.SystemInfoRt
import org.jetbrains.jewel.ui.component.Text

/**
 * The chats as tabs along the top, each with its own ×. When they don't fit they scroll sideways (with the mouse
 * wheel too), ‹ › arrows show there are more, and the selected tab is kept in view. Dragging a tab moves it
 * ([onMove] with its old and new index). A right-click on a tab calls [onContextMenu] for its menu.
 * [keys] identify the tabs, so a dragged tab keeps its state as it moves; by default, their positions.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ChatTabStrip(
    titles: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onClose: (Int) -> Unit,
    onContextMenu: (Int) -> Unit = {},
    onMove: (from: Int, to: Int) -> Unit = { _, _ -> },
    keys: List<Any> = titles.indices.toList(),
) {
    val colors = chatColors()
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    // Each tab's left edge and width in the scrolled row, by key.
    val bounds = remember { mutableStateMapOf<Any, Pair<Int, Int>>() }
    var dragged by remember { mutableStateOf<Any?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    // The order as it is now, for a drag that began before a move.
    val currentKeys by rememberUpdatedState(keys)
    val currentOnMove by rememberUpdatedState(onMove)
    val gap = with(LocalDensity.current) { TAB_GAP.toPx() }
    val edge = with(LocalDensity.current) { STRIP_EDGE.roundToPx() }

    // The selected tab, scrolled into view when it changes (a new chat is added at the end).
    val selectedKey = keys.getOrNull(selected)
    LaunchedEffect(selectedKey, keys.size, bounds[selectedKey]) {
        val (left, width) = bounds[selectedKey] ?: return@LaunchedEffect
        val viewport = scroll.viewportSize
        if (viewport == 0) return@LaunchedEffect
        // Tab positions start inside the row's padding.
        val start = left
        val end = left + width + 2 * edge
        when {
            start < scroll.value -> scroll.scrollTo(start)
            end > scroll.value + viewport -> scroll.scrollTo(end - viewport)
        }
    }

    Column(Modifier.fillMaxWidth().background(colors.background)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (scroll.canScrollBackward) {
                ScrollArrow(left = true) { scope.launch { scroll.animateScrollTo(scroll.value - scroll.viewportSize * 2 / 3) } }
            }
            Row(
                Modifier
                    .weight(1f)
                    // The mouse wheel scrolls the tabs sideways, not just a horizontal swipe.
                    .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { event ->
                        val delta = event.changes.first().scrollDelta
                        val amount = if (delta.x != 0f) delta.x else delta.y
                        if (amount != 0f && scroll.maxValue > 0) {
                            event.changes.forEach { it.consume() }
                            scope.launch { scroll.scrollBy(amount * WHEEL_STEP) }
                        }
                    }
                    .horizontalScroll(scroll)
                    .padding(start = STRIP_EDGE, end = STRIP_EDGE, top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(TAB_GAP),
            ) {
                titles.forEachIndexed { index, title ->
                    val tabKey = keys.getOrElse(index) { index }
                    key(tabKey) {
                        val currentIndex by rememberUpdatedState(index)
                        val isDragged = dragged == tabKey
                        ChatTabView(
                            title,
                            selected = index == selected,
                            onSelect = { onSelect(currentIndex) },
                            onClose = { onClose(currentIndex) },
                            onContextMenu = { onContextMenu(currentIndex) },
                            modifier = Modifier
                                // In the row's own coordinates, which scrolling doesn't change.
                                .onGloballyPositioned { bounds[tabKey] = it.positionInParent().x.toInt() to it.size.width }
                                .zIndex(if (isDragged) 1f else 0f)
                                .graphicsLayer { translationX = if (isDragged) dragOffset else 0f }
                                .pointerInput(tabKey) {
                                    detectHorizontalDragGestures(
                                        onDragStart = {
                                            dragged = tabKey
                                            dragOffset = 0f
                                        },
                                        onDragEnd = { dragged = null; dragOffset = 0f },
                                        onDragCancel = { dragged = null; dragOffset = 0f },
                                    ) { change, dx ->
                                        change.consume()
                                        dragOffset += dx
                                        // Past half of the neighbour's width, the tab takes its place.
                                        val at = currentIndex
                                        val next = currentKeys.getOrNull(at + 1)?.let { bounds[it]?.second }
                                        val previous = currentKeys.getOrNull(at - 1)?.let { bounds[it]?.second }
                                        if (dragOffset > 0 && next != null && dragOffset > next / 2f) {
                                            currentOnMove(at, at + 1)
                                            dragOffset -= next + gap
                                        } else if (dragOffset < 0 && previous != null && -dragOffset > previous / 2f) {
                                            currentOnMove(at, at - 1)
                                            dragOffset += previous + gap
                                        }
                                    }
                                },
                        )
                    }
                }
            }
            if (scroll.canScrollForward) {
                ScrollArrow(left = false) { scope.launch { scroll.animateScrollTo(scroll.value + scroll.viewportSize * 2 / 3) } }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.border.copy(alpha = 0.6f)))
    }
}

private val TAB_GAP = 2.dp
private val STRIP_EDGE = 6.dp

/** Pixels per wheel notch. */
private const val WHEEL_STEP = 40f

/** ‹ or ›, shown while tabs are hidden on that side; scrolls by two thirds of the strip. */
@Composable
private fun ScrollArrow(left: Boolean, onClick: () -> Unit) {
    val colors = chatColors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        Modifier
            .padding(top = 4.dp)
            .size(width = 20.dp, height = 24.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (hovered) colors.subtleFill else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        ChevronGlyph(if (hovered) colors.text else colors.muted, Modifier.rotate(if (left) 180f else 0f))
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ChatTabView(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onContextMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = chatColors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp)
    Column(modifier.widthIn(max = 200.dp).width(IntrinsicSize.Max)) {
        Row(
            Modifier
                .clip(shape)
                .background(
                    when {
                        selected -> colors.userBubble
                        hovered -> colors.subtleFill
                        else -> Color.Transparent
                    },
                )
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                // Right-click (or Ctrl+click on macOS) opens the tab's menu.
                .onPointerEvent(PointerEventType.Press) { event ->
                    val ctrlClick = event.buttons.isPrimaryPressed && event.keyboardModifiers.isCtrlPressed && SystemInfoRt.isMac
                    if (event.buttons.isSecondaryPressed || ctrlClick) onContextMenu()
                }
                .clickable(onClick = onSelect)
                .padding(start = 10.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                title,
                style = smallStyle(),
                color = if (selected) colors.text else colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            CloseButton(selected || hovered, onClose)
        }
        // The selected tab is underlined in Claude's orange.
        Box(Modifier.fillMaxWidth().height(2.dp).background(if (selected) colors.brand else Color.Transparent))
    }
}

/** Always there, so a tab can be closed without hunting for it; brighter on the selected or hovered tab. */
@Composable
private fun CloseButton(prominent: Boolean, onClick: () -> Unit) {
    val colors = chatColors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        Modifier
            .size(16.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (hovered) colors.text.copy(alpha = 0.12f) else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CrossGlyph(if (prominent || hovered) colors.text.copy(alpha = 0.8f) else colors.muted.copy(alpha = 0.6f), Modifier.size(8.dp))
    }
}

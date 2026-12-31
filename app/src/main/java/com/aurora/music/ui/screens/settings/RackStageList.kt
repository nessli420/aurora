package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.WholeWords
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.aurora.music.R
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackCodec
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackOrder
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.lookLabelStyle
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.playing.queueMoves
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.Switch
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.solidColors
import com.aurora.music.util.edgeScrollStep
import kotlinx.coroutines.launch

internal const val RACK_STAGES_KEY = "stages"

// the stage being carried: where it was picked up, how far it went and where it would land
private class StageDrag {
    var id by mutableStateOf<String?>(null)
    var carried by mutableFloatStateOf(0f)
    var grab = 0f
    var landing by mutableStateOf<String?>(null)
    var rest by mutableFloatStateOf(0f)
    val heights = mutableStateMapOf<String, Int>()

    fun top(order: List<String>, index: Int) = (0 until index).sumOf { heights[order[it]] ?: 0 }.toFloat()
    fun height(id: String) = (heights[id] ?: 0).toFloat()

    // the place whose middle the carried row has passed
    fun wanted(order: List<String>): Int {
        val from = order.indexOf(id)
        if (from < 0) return -1
        val middle = top(order, from) + carried + height(order[from]) / 2
        var to = from
        while (to < order.lastIndex && middle > top(order, to + 1) + height(order[to + 1]) / 2) to++
        while (to > 0 && middle < top(order, to - 1) + height(order[to - 1]) / 2) to--
        return to
    }

    fun distance(order: List<String>, from: Int, to: Int): Float =
        if (to > from) (from + 1..to).sumOf { height(order[it]).toDouble() }.toFloat() else -(to until from).sumOf { height(order[it]).toDouble() }.toFloat()
}

@Composable
internal fun RackStageList(
    rack: ProcessingRack, listState: LazyListState, onEdit: (ProcessingRackNode) -> Unit, onToggle: (ProcessingRackNode, Boolean) -> Unit,
    onMove: (String, Int) -> Unit, onBlocked: () -> Unit, menu: (ProcessingRackNode, Int) -> List<RackAction>, onAdd: () -> Unit,
) {
    val drag = remember { StageDrag() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val order = rack.nodes.map { it.id }
    val latest by rememberUpdatedState(rack)
    val move by rememberUpdatedState(onMove)
    val blocked by rememberUpdatedState(onBlocked)
    val edge = with(LocalDensity.current) { 72.dp.toPx() }
    val heard = remember(rack.nodes, rack.output) { RackOrder.heard(rack) }
    LaunchedEffect(order) { drag.heights.keys.retainAll(order.toSet()) }
    LaunchedEffect(drag.id) {
        while (drag.id != null) {
            withFrameNanos {}
            val stages = latest.nodes.map { it.id }
            val from = stages.indexOf(drag.id)
            val info = listState.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == RACK_STAGES_KEY } ?: continue
            if (from < 0) { drag.id = null; continue }
            val finger = item.offset + drag.top(stages, from) + drag.grab + drag.carried
            val step = edgeScrollStep(finger, (info.viewportSize.height - info.afterContentPadding).toFloat(), edge)
            if (step != 0f) drag.carried += listState.scrollBy(step)
        }
    }
    fun drop(keep: Boolean) {
        val id = drag.id ?: return
        val stages = latest.nodes.map { it.id }
        val from = stages.indexOf(id)
        val wanted = drag.wanted(stages)
        val to = if (keep && from >= 0) wanted.coerceIn(RackOrder.places(latest, id)) else from
        drag.landing = id
        drag.rest = drag.carried - drag.distance(stages, from, to)
        drag.id = null
        drag.carried = 0f
        if (to != from) move(id, to)
        if (keep && wanted != to) blocked()
        scope.launch {
            animate(drag.rest, 0f, animationSpec = Motion.enter()) { value, _ -> if (drag.landing == id) drag.rest = value }
            if (drag.landing == id) drag.landing = null
        }
    }
    val from = order.indexOf(drag.id)
    val to = if (from < 0) -1 else drag.wanted(order).coerceIn(RackOrder.places(rack, order[from]))
    SettingsGroup {
        BoxWithConstraints {
            // a narrow page gives its margin to the names, and large text puts the controls under them
            val side = if (maxWidth < 330.dp) 0.dp else stageSide()
            val stacked = maxWidth - side * 2 - 152.dp < 120.dp * LocalDensity.current.fontScale
            Column {
                rack.nodes.forEachIndexed { index, node ->
                    key(node.id) {
                        val carried = node.id == drag.id
                        val aside = when { from < 0 || carried -> 0f; index in from + 1..to -> -drag.height(order[from]); index in to until from -> drag.height(order[from]); else -> 0f }
                        val moved by animateFloatAsState(aside, if (from >= 0) Motion.state() else androidx.compose.animation.core.snap(), label = "stageAside")
                        val places = remember(rack.nodes) { RackOrder.places(rack, node.id) }
                        val lifted = carried || drag.landing == node.id
                        fun start(y: Float) { drag.landing = null; drag.grab = y; drag.carried = 0f; drag.id = node.id; haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                        Column(
                            Modifier.fillMaxWidth().zIndex(if (carried) 2f else if (lifted) 1f else 0f).graphicsLayer {
                                // a row that lands in a new place is laid out there already
                                translationY = when {
                                    carried -> { val top = drag.top(order, index); drag.carried.coerceIn(-top, (drag.top(order, order.size) - top - size.height).coerceAtLeast(-top)) }
                                    lifted -> drag.rest
                                    from >= 0 -> moved
                                    else -> 0f
                                }
                            }.onSizeChanged { drag.heights[node.id] = it.height },
                        ) {
                            RackStageRow(
                                node, node.stageSummary(rack, index, node.id in heard), side, stacked,
                                if (lifted) Modifier.background(solidColors().surfaceContainerHighest) else Modifier,
                                Modifier.pointerInput(node.id) {
                                    detectDragGestures(onDragStart = { start(it.y) }, onDragEnd = { drop(true) }, onDragCancel = { drop(false) }) { change, amount -> change.consume(); drag.carried += amount.y }
                                },
                                Modifier.queueMoves(index, places.first, places.last) { _, target -> onMove(node.id, target) }.pointerInput(node.id) {
                                    detectDragGesturesAfterLongPress(onDragStart = { start(it.y) }, onDragEnd = { drop(true) }, onDragCancel = { drop(false) }) { change, amount -> change.consume(); drag.carried += amount.y }
                                },
                                onEdit = { onEdit(node) }, onToggle = { onToggle(node, it) },
                            ) { menu(node, index) }
                            RackDivider(side + 48.dp, visible = !lifted)
                        }
                    }
                }
                val full = rack.nodes.size >= ProcessingRackCodec.MAX_NODES
                Row(Modifier.fillMaxWidth().then(if (full) Modifier else Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onAdd))
                    .heightIn(min = 56.dp).padding(horizontal = side, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.Filled.Add, null, tint = if (full) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary) }
                    if (full) Text(appString(R.string.rack_full, ProcessingRackCodec.MAX_NODES), Modifier.padding(end = 14.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else Text(appString(R.string.text_add_stage_931c98), style = stageTitle(), color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

// the 48 dp targets reach into the margin so that their icons line up with the other rows
@Composable
private fun stageSide() = (settingsSide() - 14.dp).coerceAtLeast(0.dp)

@Composable
private fun stageTitle() = if (isClassicLook()) MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium) else lookLabelStyle()

@Composable
private fun RackStageRow(
    node: ProcessingRackNode, summary: String, side: Dp, stacked: Boolean, modifier: Modifier, handle: Modifier, hold: Modifier,
    onEdit: () -> Unit, onToggle: (Boolean) -> Unit, menu: () -> List<RackAction>,
) {
    val name = node.shownName()
    val controls = @Composable {
        Switch(!node.bypass, onToggle, Modifier.semantics { contentDescription = name }.pointerHoverIcon(PointerIcon.Hand))
        RackMenu(appString(R.string.text_actions_for_cf6f1b, name)) { menu() }
    }
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
        Box(handle.pointerHoverIcon(PointerIcon.Hand).size(48.dp), Alignment.Center) {
            Icon(Icons.Filled.DragHandle, appString(R.string.rack_drag, name), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Column(Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onEdit).then(hold).heightIn(min = 64.dp).padding(end = 4.dp, top = 8.dp, bottom = 8.dp)
                .alpha(if (node.bypass) 0.55f else 1f), verticalArrangement = Arrangement.Center) {
                WholeWords(name, style = stageTitle())
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (stacked) Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) { controls() }
        }
        if (!stacked) controls()
    }
}

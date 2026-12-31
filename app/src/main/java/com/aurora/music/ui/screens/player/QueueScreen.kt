package com.aurora.music.ui.screens.player

import com.aurora.music.ui.playing.PlayingBars
import com.aurora.music.ui.playing.cover
import com.aurora.music.ui.playing.queueMoves
import com.aurora.music.localization.appPlural
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.auroraBackdrop
import com.aurora.music.ui.theme.isLightsTheme

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import com.aurora.music.ui.theme.OutlinedTextField
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.model.Song
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.Eyebrow
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.components.glass.GlassIconButton
import com.aurora.music.ui.theme.LocalGlassAmbient
import com.aurora.music.ui.theme.glassCard
import com.aurora.music.ui.theme.glassChip
import com.aurora.music.ui.theme.isGlassTheme
import com.aurora.music.ui.theme.liveGlassSupported
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.aurora.music.util.edgeScrollStep
import com.aurora.music.util.queueDropTarget
import com.aurora.music.model.accent

@Composable
fun QueueScreen(
    queue: List<Song>,
    currentIndex: Int,
    isPlaying: Boolean,
    onJump: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onClear: () -> Unit,
    onSaveAsPlaylist: (String) -> Unit,
    onClose: () -> Unit,
    onOpenMix: () -> Unit = {},
    editable: Boolean = true,
    shown: Boolean = true,
    // where autoplay's picks start, or -1; they get their own heading after your own songs
    autoplayFrom: Int = -1,
    // songs shuffle with autoplay mixed in among yours, marked with its sign
    smartPicks: Set<String> = emptySet(),
    onUndo: (() -> Unit)? = null,
    heard: Song? = null,
) {
    val cover = MaterialTheme.colorScheme.cover
    var locked by remember { mutableStateOf(false) }
    // the glass in the queue bends the queue's own wash, recorded on its own
    val wash = if (isGlassTheme() && liveGlassSupported) rememberLayerBackdrop() else null
    val washed = if (isLightsTheme()) Modifier.auroraBackdrop() else Modifier
        .background(MaterialTheme.colorScheme.background)
        .background(
            Brush.verticalGradient(
                listOf(cover.copy(alpha = 0.55f), cover.copy(alpha = 0.14f), MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.background)
            )
        )

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalGlassAmbient provides wash) {
        DragToDismiss(onDismiss = onClose, enabled = !locked, shown = shown) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (wash == null) washed else Modifier)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            if (wash != null) Box(Modifier.matchParentSize().layerBackdrop(wash).then(washed))
            QueueContent(
                queue = queue, currentIndex = currentIndex, isPlaying = isPlaying,
                onJump = onJump, onRemove = onRemove, onMove = onMove, onClear = onClear,
                onSaveAsPlaylist = onSaveAsPlaylist, onOpenMix = onOpenMix, editable = editable, onUndo = onUndo,
                onClose = onClose, onLockChange = { locked = it }, autoplayFrom = autoplayFrom, smartPicks = smartPicks, heard = heard,
                modifier = Modifier.align(Alignment.TopCenter).widthIn(max = 880.dp).fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBars).padding(horizontal = 16.dp),
            )
        }
        }
    }
}

@Composable
fun QueueContent(
    queue: List<Song>,
    currentIndex: Int,
    isPlaying: Boolean,
    onJump: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onClear: () -> Unit,
    onSaveAsPlaylist: (String) -> Unit,
    onOpenMix: () -> Unit,
    editable: Boolean,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    showTitle: Boolean = true,
    showActions: Boolean = true,
    onLockChange: (Boolean) -> Unit = {},
    onUndo: (() -> Unit)? = null,
    autoplayFrom: Int = -1,
    smartPicks: Set<String> = emptySet(),
    // the playing song as the mini player names it: a station's shows the song it announces
    heard: Song? = null,
) {
    val current = queue.getOrNull(currentIndex)
    val named = heard?.takeIf { it.id == current?.id } ?: current
    val startIdx = (currentIndex + 1).coerceAtLeast(0)
    // index math instead of queue-sized lists so long queues don't allocate per recomposition
    val upcomingCount = (queue.size - startIdx).coerceAtLeast(0)
    val autoplay = autoplayFrom.takeIf { it in startIdx until queue.size }
    val yours = if (autoplay != null) autoplay - startIdx else upcomingCount
    val playedCount = currentIndex.coerceIn(0, queue.size)
    val accent = MaterialTheme.colorScheme.primary
    val glass = isGlassTheme()
    val rowHeight = 64.dp
    val rowPx = with(LocalDensity.current) { rowHeight.toPx() }

    var dragIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    var grabY by remember { mutableFloatStateOf(0f) }
    var pinned by remember { mutableStateOf<PinnableContainer.PinnedHandle?>(null) }
    fun endDrag() { dragIndex = -1; dragOffset = 0f; pinned?.release(); pinned = null }
    var showHistory by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(dragIndex >= 0 || showSaveDialog) { onLockChange(dragIndex >= 0 || showSaveDialog) }
    // a queue change restarts the row gestures without a cancel callback
    LaunchedEffect(startIdx, queue.size) { endDrag() }
    LaunchedEffect(dragIndex >= 0) {
        while (dragIndex >= 0) {
            withFrameNanos {}
            val step = edgeScrollStep(fingerY, listState.layoutInfo.viewportSize.height.toFloat(), rowPx)
            if (step != 0f) dragOffset += listState.scrollBy(step)
        }
    }

            Column(modifier) {
                if (onClose != null || showTitle || showActions) Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (onClose != null) {
                        if (glass) GlassIconButton(Icons.Filled.KeyboardArrowDown, appString(R.string.text_close_bbfa77), onClose, Modifier.padding(4.dp))
                        else Icon(Icons.Filled.KeyboardArrowDown, appString(R.string.text_close_bbfa77), modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable(onClick = onClose).padding(10.dp))
                        // as wide as the two actions on the right, so the title sits centered over the mix studio button
                        if (showActions) Spacer(Modifier.width(48.dp))
                        Spacer(Modifier.weight(1f))
                    }
                    if (showTitle) Text(appString(R.string.text_queue_d325fc), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black)
                    Spacer(Modifier.weight(1f))
                    if (showActions) Row(if (glass) Modifier.glassChip() else Modifier) {
                        if (onUndo != null) UndoQueueButton(onUndo)
                        Icon(
                            Icons.AutoMirrored.Filled.PlaylistAdd, appString(R.string.text_save_queue_as_playlist_7f09d8),
                            tint = if (queue.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f) else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(48.dp).paperClip(CircleShape)
                                .clickable(enabled = queue.isNotEmpty()) { showSaveDialog = true }.padding(12.dp),
                        )
                        Icon(
                            Icons.Filled.DeleteSweep, appString(R.string.text_clear_queue_984301),
                            tint = if (upcomingCount == 0 || !editable) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f) else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(48.dp).paperClip(CircleShape)
                                .clickable(enabled = upcomingCount > 0 && editable, onClick = onClear).padding(12.dp),
                        )
                    }
                }

                TextButton(onClick = onOpenMix, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.GraphicEq, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (editable) appString(R.string.text_open_mix_studio_9ddf16) else appString(R.string.text_edit_mix_in_studio_5e8df8))
                }
                if (current != null && named != null) {
                    Row(
                        Modifier.fillMaxWidth().then(if (glass) Modifier.padding(vertical = 8.dp).glassCard(MaterialTheme.shapes.medium, accent).padding(10.dp)
                            else Modifier.padding(vertical = 14.dp)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(current.artworkUrl, accent, Modifier.size(64.dp), corner = 14.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Eyebrow(appString(R.string.text_now_playing_586fa7), accent)
                            Spacer(Modifier.height(2.dp))
                            Text(named.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(named.artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        PlayingBars(accent, Modifier.padding(end = 4.dp).size(22.dp), animated = isPlaying)
                    }
                }

                Box(Modifier.fillMaxWidth().weight(1f)) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope { while (true) fingerY = awaitPointerEvent(PointerEventPass.Initial).changes.first().position.y }
                }) {
                    if (playedCount > 0) {
                        item {
                            Row(
                                Modifier.fillMaxWidth().paperClip(RoundedCornerShape(10.dp))
                                    .clickable { showHistory = !showHistory }.padding(vertical = 8.dp, horizontal = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    appString(R.string.text_previously_played_bf618e, (playedCount)),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Black,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    if (showHistory) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        if (showHistory) {
                            items(playedCount) { hi ->
                                val i = playedCount - 1 - hi
                                QueueTrackRow(
                                    song = queue[i], index = null, rowHeight = rowHeight,
                                    dimmed = true, onClick = { onJump(i) }, onRemove = null, dragHandle = null,
                                )
                            }
                        }
                    }

                    // with only autoplay's picks to come, its heading says what's next on its own
                    if (yours > 0 || autoplay == null) item {
                        Text(
                            if (yours == 0) appString(R.string.text_nothing_up_next_295357) else appString(R.string.queue_track_count, appPlural(R.plurals.track_count, yours)),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Black,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    items(upcomingCount) { vi ->
                        val i = startIdx + vi
                        val dragging = i == dragIndex
                        // pinned so the gesture survives auto-scrolling its slot off screen
                        val pinnable = LocalPinnableContainer.current
                        Column {
                        if (i == autoplay) AutoplayHeading()
                        QueueTrackRow(
                            song = queue[i],
                            index = vi + 1,
                            rowHeight = rowHeight,
                            modifier = (if (dragging) Modifier.alpha(0f) else Modifier)
                                .then(if (editable) Modifier.queueMoves(i, startIdx, queue.size - 1, onMove) else Modifier),
                            onClick = { onJump(i) },
                            onRemove = if (editable) ({ onRemove(i) }) else null,
                            picked = queue[i].id in smartPicks,
                            // key on i/startIdx so gesture re-captures fresh indices when current advances or rows shift
                            dragHandle = if (!editable) null else Modifier.pointerInput(queue.size, i, startIdx) {
                                detectDragGestures(
                                    onDragStart = { at ->
                                        dragIndex = i; dragOffset = 0f; pinned = pinnable?.pin()
                                        grabY = at.y + (rowPx - size.height) / 2
                                    },
                                    onDragEnd = {
                                        val target = queueDropTarget(dragIndex, dragOffset, rowPx, startIdx, queue.size - 1)
                                        if (target != dragIndex && dragIndex >= 0) onMove(dragIndex, target)
                                        endDrag()
                                    },
                                    onDragCancel = { endDrag() },
                                    onDrag = { change, amount -> change.consume(); dragOffset += amount.y },
                                )
                            },
                        )
                        }
                    }
                }
                // drawn over the list at the finger, lazylist parks a pinned off-screen slot beside the visible rows
                queue.getOrNull(dragIndex)?.let { song ->
                    QueueTrackRow(
                        song = song, index = dragIndex - startIdx + 1, rowHeight = rowHeight,
                        dragging = true, dragOffset = fingerY - grabY,
                        onClick = {}, onRemove = {}, dragHandle = Modifier, picked = song.id in smartPicks,
                    )
                }
                }
            }

    if (showSaveDialog) {
        SaveQueueDialog(
            onSave = { name -> onSaveAsPlaylist(name); showSaveDialog = false },
            onDismiss = { showSaveDialog = false },
        )
    }
}

@Composable
fun QueueActions(queue: List<Song>, currentIndex: Int, editable: Boolean, onClear: () -> Unit, onSaveAsPlaylist: (String) -> Unit,
    onUndo: (() -> Unit)? = null) {
    var showSaveDialog by remember { mutableStateOf(false) }
    val hasUpcoming = currentIndex + 1 < queue.size
    val colors = MaterialTheme.colorScheme
    if (onUndo != null) UndoQueueButton(onUndo)
    androidx.compose.material3.IconButton(onClick = { showSaveDialog = true }, enabled = queue.isNotEmpty()) {
        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, appString(R.string.text_save_queue_as_playlist_7f09d8),
            tint = if (queue.isEmpty()) colors.onSurfaceVariant.copy(alpha = 0.35f) else colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
    }
    androidx.compose.material3.IconButton(onClick = onClear, enabled = hasUpcoming && editable) {
        Icon(Icons.Filled.DeleteSweep, appString(R.string.text_clear_queue_984301),
            tint = if (!hasUpcoming || !editable) colors.onSurfaceVariant.copy(alpha = 0.35f) else colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
    }
    if (showSaveDialog) {
        SaveQueueDialog(
            onSave = { name -> onSaveAsPlaylist(name); showSaveDialog = false },
            onDismiss = { showSaveDialog = false },
        )
    }
}

@Composable
private fun UndoQueueButton(onUndo: () -> Unit) {
    androidx.compose.material3.IconButton(onClick = onUndo) {
        Icon(Icons.AutoMirrored.Filled.Undo, appString(R.string.undo_queue_replacement))
    }
}

// index null = history row no number/drag, dragHandle null = no reorder handle
@Composable
private fun QueueTrackRow(
    song: Song,
    index: Int?,
    rowHeight: androidx.compose.ui.unit.Dp,
    dragging: Boolean = false,
    dragOffset: Float = 0f,
    dimmed: Boolean = false,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
    dragHandle: Modifier?,
    picked: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .height(rowHeight)
            .graphicsLayer {
                translationY = dragOffset
                if (dragging) { shadowElevation = 16f; scaleX = 1.02f; scaleY = 1.02f }
            }
            // the tile sits inside the row height, which the drag maths depends on
            .then(if (isGlassTheme()) Modifier.padding(vertical = 2.dp)
                .then(if (dragging) Modifier.paperClip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier)
                .glassCard(RoundedCornerShape(16.dp))
                else Modifier.paperClip(RoundedCornerShape(14.dp)).background(if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) {
            if (index != null) Text("$index", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Artwork(song.artworkUrl, song.accent, Modifier.size(44.dp), corner = 10.dp)
        Spacer(Modifier.width(12.dp))
        val alpha = if (dimmed) 0.6f else 1f
        Column(Modifier.weight(1f)) {
            Text(
                song.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (picked) {
                    Icon(Icons.Filled.AllInclusive, appString(R.string.autoplay_heading), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(formatTime(song.durationSec), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        if (onRemove != null) {
            Spacer(Modifier.width(if (dragHandle != null) 12.dp else 0.dp))
            Icon(
                Icons.Filled.Close, appString(R.string.text_remove_e96390),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable(onClick = onRemove).padding(14.dp),
            )
        }
        if (dragHandle != null) {
            Icon(
                Icons.Filled.DragHandle, appString(R.string.text_reorder_33d997),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp).then(dragHandle).padding(12.dp),
            )
        }
    }
}

@Composable
private fun SaveQueueDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(appString(R.string.text_save_queue_as_playlist_7f09d8), fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it },
                label = { Text(appString(R.string.text_playlist_name_544f75)) }, singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onSave(name.trim()) }, enabled = name.isNotBlank()) { Text(appString(R.string.text_save_efc007)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } },
    )
}

// spotify-style: what plays once your own songs run out, picked from what you've been listening to
@Composable
private fun AutoplayHeading() {
    Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.AllInclusive, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(appString(R.string.autoplay_heading), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onSurface)
        }
        Text(appString(R.string.autoplay_heading_detail), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

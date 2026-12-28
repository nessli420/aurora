package com.aurora.music.ui.screens.stats

import com.aurora.music.ui.components.LookTopBar
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.blockInk
import com.aurora.music.ui.theme.block
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.pressClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.*
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.data.*
import com.aurora.music.ui.components.Artwork
import com.aurora.music.util.accentFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate

private data class InboxState(val windows: List<RecapWindow>, val seen: Set<String>, val history: List<PlayEvent>, val loading: Boolean,
    val markRead: (Set<String>) -> Unit) {
    val unread get() = windows.count { it.key !in seen }
}

@Composable
private fun rememberInbox(): InboxState {
    val context = LocalContext.current
    val store = (context.applicationContext as AuroraApplication).container.playHistory
    val history by remember(store) { store.history.paced() }.collectAsStateWithLifecycle(store.history.value)
    val prefs = remember { context.getSharedPreferences("recap_inbox", 0) }
    var seen by remember { mutableStateOf(prefs.getStringSet("seen", emptySet()).orEmpty().toSet()) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "seen") seen = prefs.getStringSet("seen", emptySet()).orEmpty().toSet()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        seen = prefs.getStringSet("seen", emptySet()).orEmpty().toSet()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var today by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(Unit) { while (true) { today = LocalDate.now(); delay(60_000) } }
    // listening ticks keep the head timestamp and recaps only read timestamps
    val recaps by produceState<List<RecapWindow>?>(null, history.size, history.firstOrNull()?.timestamp, today) {
        value = withContext(Dispatchers.Default) { ListeningRecaps.available(history, today) }
    }
    val imported by produceState(emptySet<String>(), history.size, today) {
        value = withContext(Dispatchers.Default) { ListeningRecaps.importedOnly(history, today) }
    }
    return InboxState(recaps.orEmpty(), seen + imported, history, recaps == null) { keys ->
        val updated = prefs.getStringSet("seen", emptySet()).orEmpty().toSet() + keys
        prefs.edit().putStringSet("seen", updated).apply()
        seen = updated
    }
}

@Composable
fun RecapInboxButton(onOpen: () -> Unit) {
    val inbox = rememberInbox()
    Box {
        com.aurora.music.ui.screens.home.IconPill(Icons.Outlined.Notifications,
            if (inbox.unread > 0) appString(R.string.text_alerts_new_recaps_8837f7, (inbox.unread)) else appString(R.string.text_alerts_d0efe0), onOpen)
        if (inbox.unread > 0) Badge(Modifier.align(Alignment.TopEnd)) { Text(inbox.unread.coerceAtMost(99).toString()) }
    }
}

@Composable
fun RecapInboxScreen(contentPadding: PaddingValues, onBack: () -> Unit, onOpen: (RecapWindow) -> Unit) {
    val inbox = rememberInbox()
    var filter by rememberSaveable { mutableStateOf("ALL") }
    val windows = inbox.windows.filter { filter == "ALL" || it.period.name == filter }
    val featured = windows.firstOrNull()
    val remaining = windows.drop(1)
    fun open(window: RecapWindow) { inbox.markRead(setOf(window.key)); onOpen(window) }
    var story by remember { mutableStateOf<RecapWindow?>(null) }
    fun play(window: RecapWindow): (() -> Unit)? = if (!RecapStories.isOpen(window)) null else ({ inbox.markRead(setOf(window.key)); story = window })
    story?.let { window -> RecapStoryDialog(window, { story = null }) { story = null; onOpen(window) } }
    Column(Modifier.fillMaxSize()) {
        if (!isClassicLook()) LookTopBar(appString(R.string.text_notifications_753a22), onBack) {
            if (inbox.unread > 0) TextButton(onClick = { inbox.markRead(inbox.windows.map { it.key }.toSet()) }) { Text(appString(R.string.text_mark_all_read_8958e2), maxLines = 1) }
        }
        else Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36)) }
            Text(appString(R.string.text_notifications_753a22), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            AnimatedVisibility(inbox.unread > 0, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
                TextButton(onClick = { inbox.markRead(inbox.windows.map { it.key }.toSet()) }) { Text(appString(R.string.text_mark_all_read_8958e2), maxLines = 1) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = contentPadding.calculateBottomPadding() + 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Column(Modifier.padding(top = 14.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(appString(R.string.text_your_listening_revisited_9ea31f), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
                    Text(if (inbox.unread > 0) appString(R.string.recap_new_count, (inbox.unread)) else appString(R.string.text_the_songs_artists_and_moments_that_made_your_days_641b13), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { StatChip(filter == "ALL", appString(R.string.text_all_6a7208)) { filter = "ALL" } }
                    items(RecapPeriod.entries.filter { it != RecapPeriod.ALL }) { period ->
                        StatChip(filter == period.name, period.label) { filter = period.name }
                    }
                }
            }
            if (inbox.loading) item { LoadingState() }
            else if (featured == null) item {
                EmptyState(Icons.Outlined.Headphones, appString(R.string.text_good_listening_takes_time_eac7f9),
                    subtitle = if (filter == "ALL") appString(R.string.text_listen_today_and_come_back_tomorrow_for_your_first_recap_9a9aec) else appString(R.string.recap_pending))
            }
            else {
                item(key = "featured:${featured.key}") { RecapNotification(featured, inbox.history, featured.key !in inbox.seen, true, play(featured)) { open(featured) } }
                val new = remaining.filter { it.key !in inbox.seen }
                val read = remaining.filter { it.key in inbox.seen }
                if (new.isNotEmpty()) {
                    item { Text(appString(R.string.text_ready_to_open_3b5015), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                    items(new, key = { it.key }) { window -> RecapNotification(window, inbox.history, true, false, play(window)) { open(window) } }
                }
                if (read.isNotEmpty()) {
                    item { Text(appString(R.string.text_your_archive_3a5ad5), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                    items(read, key = { it.key }) { window -> RecapNotification(window, inbox.history, false, false, play(window)) { open(window) } }
                }
            }
        }
    }
}

@Composable
private fun RecapNotification(window: RecapWindow, history: List<PlayEvent>, unread: Boolean, featured: Boolean, onPlay: (() -> Unit)?, onOpen: () -> Unit) {
    val recap by produceState<ListeningRecap?>(null, history, window) { value = withContext(Dispatchers.Default) { ListeningRecaps.build(history, window) } }
    val top = recap?.artists?.maxByOrNull { it.millis }
    val palette = MaterialTheme.colorScheme
    val brush = if (featured) Brush.linearGradient(listOf(palette.primaryContainer, palette.tertiaryContainer)) else Brush.linearGradient(listOf(palette.surfaceContainerHigh, palette.surfaceContainerHigh))
    val textColor = if (featured) blockInk(palette.onPrimaryContainer) else palette.onSurface
    Column(Modifier.fillMaxWidth().block(RoundedCornerShape(if (featured) 28.dp else 20.dp), brush, edge = 0.dp, horizontal = if (featured) 22.dp else 18.dp, vertical = if (featured) 22.dp else 18.dp, press = Modifier.pressClickable(onClick = onOpen)), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (featured) appString(R.string.recap_latest_title, window.period.label) else appString(R.string.recap_title, window.period.label), style = MaterialTheme.typography.labelLarge, color = textColor, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (unread) Box(Modifier.paperClip(CircleShape).background(palette.primary).padding(horizontal = 10.dp, vertical = 4.dp)) { Text(appString(R.string.text_new_6403f2), style = MaterialTheme.typography.labelSmall, color = palette.onPrimary) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Artwork(top?.artwork.orEmpty(), accentFor(top?.id.orEmpty()), Modifier.size(if (featured) 80.dp else 56.dp), corner = 16.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(window.label, style = if (featured) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = textColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (top != null) Text(appString(R.string.text_led_by_ba943b, (top.name)), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, color = textColor.copy(alpha = .8f))
            }
        }
        recap?.let { data ->
            Text(appString(R.string.text_min_listened_plays_e46cc3, (data.minutes), (data.plays)), style = if (featured) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium, fontWeight = if (featured) FontWeight.Bold else FontWeight.Normal, color = textColor)
        }
        if (onPlay != null) Row(Modifier.paperClip(CircleShape).background(palette.primary).pressClickable(onClick = onPlay).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp), tint = palette.onPrimary)
            Text(appString(R.string.story_play, window.label), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge, color = palette.onPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (featured) Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(appString(R.string.text_open_your_recap_fc027d), modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = textColor)
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = textColor)
        }
    }
}

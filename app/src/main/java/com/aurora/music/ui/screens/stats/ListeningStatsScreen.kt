package com.aurora.music.ui.screens.stats

import com.aurora.music.ui.theme.blockSide
import com.aurora.music.ui.components.LookTopBar
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.blockInk
import com.aurora.music.ui.theme.block
import com.aurora.music.localization.appPlural
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.History
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.pressClickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import com.aurora.music.ui.theme.TextButton
import androidx.compose.material3.AlertDialog
import com.aurora.music.ui.theme.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.launch
import com.aurora.music.data.RecapWindow
import com.aurora.music.data.RecapPeriod
import com.aurora.music.data.ListeningRecaps
import com.aurora.music.data.RecapStories
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.data.RankedItem
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.SectionHeader
import com.aurora.music.util.accentFor
import com.aurora.music.data.clockText
import com.aurora.music.data.dayText
import com.aurora.music.data.label
import com.aurora.music.data.paced

@Composable
fun ListeningStatsScreen(contentPadding: PaddingValues, onBack: () -> Unit, onPlay: (String) -> Unit, onOpenDetail: (String, String) -> Unit,
    initialWindow: com.aurora.music.data.RecapWindow? = null, onOpenInsights: ((RecapWindow) -> Unit)? = null) {
    val context = LocalContext.current
    val store = (context.applicationContext as AuroraApplication).container.playHistory
    val insights by (context.applicationContext as AuroraApplication).container.settingsStore.insightsPrefs
        .collectAsStateWithLifecycle(initialValue = com.aurora.music.data.InsightsPrefs())
    val history by remember(store) { store.history.paced() }.collectAsStateWithLifecycle(store.history.value)
    val settings = (context.applicationContext as AuroraApplication).container.settingsStore
    val earlierMs by settings.historicalListeningMs.collectAsStateWithLifecycle(initialValue = 0L)
    var editingEarlier by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var window by remember(initialWindow) { mutableStateOf(initialWindow ?: RecapWindow.containing(RecapPeriod.DAY, java.time.LocalDate.now().minusDays(1))) }
    var byMinutes by remember { mutableStateOf(false) }
    var playingStory by remember { mutableStateOf(false) }
    val recap by produceState(ListeningRecaps.build(emptyList(), window), history, window) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ListeningRecaps.build(history, window) } }
    val previous by produceState(ListeningRecaps.build(emptyList(), window.move(-1)), history, window) {
        // nothing comes before all time
        if (window.period != RecapPeriod.ALL) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ListeningRecaps.build(history, window.move(-1)) }
    }
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Column(Modifier.fillMaxWidth()) {
        if (!isClassicLook()) LookTopBar(appString(R.string.text_your_listening_recap_2d4efe), onBack)
        else Row(Modifier.fillMaxWidth().padding(top = topInset + 6.dp, start = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onBack).padding(8.dp))
            Text(appString(R.string.text_your_listening_recap_2d4efe), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            item {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = pageSide(12.dp), vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RecapPeriod.entries.forEach { period ->
                        StatChip(window.period == period, period.label) { window = RecapWindow.containing(period, if (window.period == RecapPeriod.ALL) java.time.LocalDate.now().minusDays(1) else window.start) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = window.period != RecapPeriod.ALL, onClick = { window = window.move(-1) }) { Text("‹", style = MaterialTheme.typography.headlineMedium) }
                    Column(Modifier.weight(1f).clickable(enabled = window.period != RecapPeriod.ALL) {
                        android.app.DatePickerDialog(context, { _, y, m, d -> window = RecapWindow.containing(window.period, java.time.LocalDate.of(y, m + 1, d)) }, window.start.year, window.start.monthValue - 1, window.start.dayOfMonth).apply {
                            datePicker.maxDate = System.currentTimeMillis(); show()
                        }
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(window.label, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (window.period == RecapPeriod.ALL) appString(R.string.text_your_complete_history_990be7) else if (window.end.isAfter(java.time.LocalDate.now())) appString(R.string.text_in_progress_choose_date_0239bc) else appString(R.string.text_choose_date_e7877f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(enabled = window.end <= java.time.LocalDate.now(), onClick = { window = window.move(1) }) { Text("›", style = MaterialTheme.typography.headlineMedium) }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = blockSide(16.dp), vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatCard("${recap.plays}", appString(R.string.text_plays_a6bc73), Modifier.weight(1f))
                    StatCard("${recap.minutes + if (window.period == RecapPeriod.ALL) earlierMs / 60_000 else 0}", appString(R.string.text_minutes_092f99), Modifier.weight(1f))
                    StatCard("${recap.artists.size}", appString(R.string.text_artists_1528d8), Modifier.weight(1f))
                }
                Text(appString(R.string.text_plays_count_after_30_seconds_or_half_of_a_shorter_song_private_se_333c7b), Modifier.padding(horizontal = pageSide(16.dp), vertical = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (recap.estimated) Text(appString(R.string.text_older_plays_use_estimated_listening_time_from_track_lengths_768fa0), Modifier.padding(horizontal = pageSide(16.dp)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (recap.unknownTime > 0) Text(appString(R.string.history_import_stats_unknown), Modifier.padding(horizontal = pageSide(16.dp)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (window.period == RecapPeriod.ALL) Row(Modifier.fillMaxWidth().padding(start = pageSide(16.dp), end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (earlierMs > 0) Text(appString(R.string.earlier_listening_included, listeningDuration(earlierMs), listeningDuration(recap.millis)), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton({ editingEarlier = true }) { Text(appString(if (earlierMs > 0) R.string.text_edit_530164 else R.string.earlier_listening_add)) }
                }
                if (RecapStories.isOpen(window) && (recap.plays > 0 || recap.millis > 0)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = blockSide(16.dp), vertical = 8.dp).block(RoundedCornerShape(18.dp), Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer)), edge = 4.dp, horizontal = 16.dp, vertical = 16.dp, press = Modifier.pressClickable { playingStory = true }), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.PlayArrow, null, tint = if (!isClassicLook()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(appString(R.string.story_play, window.label), Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold, color = blockInk(MaterialTheme.colorScheme.onPrimaryContainer), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (onOpenInsights != null && insights.enabled) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = blockSide(16.dp), vertical = 8.dp).block(RoundedCornerShape(18.dp), MaterialTheme.colorScheme.primaryContainer, edge = 4.dp, horizontal = 16.dp, vertical = 16.dp, press = Modifier.pressClickable { onOpenInsights(window) }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(appString(R.string.insights_open_period), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold, color = blockInk(MaterialTheme.colorScheme.onPrimaryContainer))
                        Text("›", style = MaterialTheme.typography.titleLarge, color = blockInk(MaterialTheme.colorScheme.onPrimaryContainer))
                    }
                }
            }
            if (recap.millis == 0L && recap.plays == 0) item { EmptyState(Icons.Filled.History, appString(R.string.text_no_listening_recorded_in_this_period_choose_another_date_or_play_ed4ba2)) }
            else {
                item { RecapInsights(recap, previous) }
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = blockSide(16.dp), vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatCard("${recap.songs.size}", appString(R.string.text_unique_songs_5af512), Modifier.weight(1f))
                        StatCard("${recap.albums.size}", appString(R.string.text_albums_4c45e7), Modifier.weight(1f))
                        StatCard("${recap.activeDays}", appString(R.string.text_active_days_340f3c), Modifier.weight(1f))
                    }
                    if (window.period != RecapPeriod.DAY) {
                        Text(appString(R.string.text_busiest_day_min_per_active_day_8cd6fd, recap.busiestDay?.let { dayText(it) }.orEmpty(), (recap.minutes / recap.activeDays.coerceAtLeast(1))), Modifier.padding(horizontal = pageSide(16.dp)), style = MaterialTheme.typography.bodyMedium)
                    }
                    ListeningClock(recap.hourly.map { (it / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }.toIntArray())
                    Row(Modifier.padding(horizontal = pageSide(16.dp)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatChip(!byMinutes, appString(R.string.text_most_played_14202e)) { byMinutes = false }
                        StatChip(byMinutes, appString(R.string.text_most_minutes_0d8b47)) { byMinutes = true }
                    }
                }
                listOf(appString(R.string.text_top_artists_4920f8) to recap.artists, appString(R.string.text_top_songs_ad7864) to recap.songs, appString(R.string.text_top_albums_4dfdc0) to recap.albums).forEachIndexed { kind, (title, ranks) ->
                    val sorted = if (byMinutes) ranks.sortedByDescending { it.millis } else ranks
                    item { SectionHeader(title, Modifier.padding(horizontal = pageSide(16.dp), vertical = 16.dp)) }
                    items(sorted.take(if (window.period == RecapPeriod.DAY) 5 else 20).size) { index ->
                        val r = sorted[index]
                        RankRow(index + 1, RankedItem(r.id, r.name, appString(R.string.text_min_plays_a8ae99, (r.millis / 60_000), (r.plays)) + if (kind == 0) "" else " · ${r.artist}", r.artwork, r.plays), kind == 0) {
                            if (r.id.isNotBlank()) { if (kind == 1) onPlay(r.id) else onOpenDetail(if (kind == 0) "artist" else "album", r.id) }
                        }
                    }
                }
                item { RecapSummary(recap) }
            }
        }
    }
    if (playingStory) RecapStoryDialog(window, { playingStory = false })
    if (editingEarlier) EarlierListeningDialog(earlierMs, onDismiss = { editingEarlier = false }) { ms ->
        editingEarlier = false
        scope.launch { settings.setHistoricalListeningMs(ms) }
    }
}

internal fun listeningDuration(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) appString(R.string.detail_duration_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
    else appString(R.string.detail_duration_minutes, minutes.toInt())
}

@Composable
private fun EarlierListeningDialog(earlierMs: Long, onDismiss: () -> Unit, onSave: (Long) -> Unit) {
    var hours by remember { mutableStateOf(if (earlierMs > 0) "${earlierMs / 3_600_000}" else "") }
    var minutes by remember { mutableStateOf(if (earlierMs > 0) "${earlierMs / 60_000 % 60}" else "") }
    val parsed = ListeningRecaps.historicalMillis(hours, minutes)
    val numeric = KeyboardOptions(keyboardType = KeyboardType.Number)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(appString(R.string.earlier_listening_title), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(appString(R.string.earlier_listening_body), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(hours, { hours = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f), label = { Text(appString(R.string.earlier_listening_hours)) },
                        singleLine = true, isError = parsed == null, keyboardOptions = numeric)
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), label = { Text(appString(R.string.text_minutes_092f99)) },
                        singleLine = true, isError = parsed == null, keyboardOptions = numeric)
                }
            }
        },
        confirmButton = { TextButton(enabled = parsed != null, onClick = { parsed?.let(onSave) }) { Text(appString(R.string.text_save_efc007)) } },
        dismissButton = {
            Row {
                if (earlierMs > 0) TextButton({ onSave(0) }) { Text(appString(R.string.text_remove_e96390), color = MaterialTheme.colorScheme.error) }
                TextButton(onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) }
            }
        },
    )
}

@Composable
private fun StreakCard(current: Int, longest: Int) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = blockSide(16.dp), vertical = 6.dp)
            .block(RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainerHigh, edge = 4.dp, horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.LocalFireDepartment, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (current > 0) appString(R.string.text_day_streak_661711, (current)) else appString(R.string.text_no_active_streak_7f1a27), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(appString(R.string.longest_streak, appPlural(R.plurals.day_count, (longest))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ListeningClock(byHour: IntArray) {
    val max = (byHour.maxOrNull() ?: 0).coerceAtLeast(1)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = blockSide(16.dp), vertical = 6.dp)
            .block(RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainerHigh, edge = 4.dp, horizontal = 16.dp, vertical = 16.dp),
    ) {
        Text(appString(R.string.text_listening_clock_ec2eb4), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().height(80.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (h in 0 until 24) {
                val frac = (byHour[h].toFloat() / max).coerceIn(0.03f, 1f)
                Box(
                    Modifier.weight(1f).fillMaxHeight(frac).paperClip(RoundedCornerShape(3.dp))
                        .background(if (byHour[h] > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(0, 6, 12, 18, 23).forEach {
                Text(clockText(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatCard(value: String, label: String, modifier: Modifier) {
    Column(modifier.block(RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainerHigh, edge = 4.dp, horizontal = 8.dp, vertical = 16.dp), horizontalAlignment = if (!isClassicLook()) Alignment.Start else Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = blockInk(MaterialTheme.colorScheme.primary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RankRow(rank: Int, item: RankedItem, circle: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().paperClip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = pageSide(16.dp), vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$rank", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(28.dp))
        Artwork(item.artworkUrl, accentFor(item.id.ifBlank { item.name }), Modifier.size(48.dp), corner = if (circle) 48.dp else 10.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name.ifBlank { appString(R.string.text_unknown_bc7819) }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)).padding(horizontal = 10.dp, vertical = 4.dp)) {
            Text("${item.count}×", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

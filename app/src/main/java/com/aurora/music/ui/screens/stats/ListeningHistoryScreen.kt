package com.aurora.music.ui.screens.stats

import com.aurora.music.ui.components.LookTopBar
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.blockInk
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Place
import com.aurora.music.ui.components.EmptyState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.data.ListeningDay
import com.aurora.music.data.dayHeading
import com.aurora.music.data.listeningDays
import com.aurora.music.ui.components.Artwork
import com.aurora.music.util.accentFor
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

@Composable
fun ListeningHistoryScreen(contentPadding: PaddingValues, onBack: () -> Unit, onPlay: (String) -> Unit, onShowOnMap: ((String, Long) -> Unit)? = null) {
    val container = (LocalContext.current.applicationContext as AuroraApplication).container
    val history by container.playHistory.history.collectAsStateWithLifecycle()
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val timeFmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val insights by container.settingsStore.insightsPrefs.collectAsStateWithLifecycle(initialValue = com.aurora.music.data.InsightsPrefs())
    // an entry gets a map button when it falls inside a located play of the same song
    val located by androidx.compose.runtime.produceState(emptyMap<String, List<LongRange>>(), history.size, insights.enabled) {
        value = if (!insights.enabled || onShowOnMap == null) emptyMap() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            container.listeningDetails.located().groupBy { it.track.songId }.mapValues { (_, plays) -> plays.map { (it.startedAt - 60_000)..(it.endedAt + 60_000) } }
        }
    }
    // the rows show nothing a listening tick changes, so only a new play sorts them into days again
    val days by androidx.compose.runtime.produceState<List<ListeningDay>?>(null, history.size, history.firstOrNull()?.timestamp) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { listeningDays(history) }
    }

    Column(Modifier.fillMaxWidth()) {
        if (!isClassicLook()) LookTopBar(appString(R.string.text_listening_history_bd9991), onBack)
        else Row(Modifier.fillMaxWidth().padding(top = topInset + 6.dp, start = 8.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onBack).padding(8.dp))
            Spacer(Modifier.width(8.dp))
            Text(appString(R.string.text_listening_history_bd9991), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (history.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(Icons.Filled.History, appString(R.string.text_nothing_played_yet_9503da),
                    subtitle = appString(R.string.text_your_recently_played_tracks_will_appear_here_0bdf0b))
            }
            return@Column
        }
        val today = LocalDate.now()
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            days.orEmpty().forEach { day ->
                val events = day.plays
                item {
                    Text(dayLabel(day.date, today), style = if (!isClassicLook()) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Black, color = blockInk(MaterialTheme.colorScheme.primary), modifier = Modifier.padding(start = pageSide(20.dp), top = 16.dp, bottom = 6.dp))
                }
                items(events.size) { i ->
                    val e = events[i]
                    Row(
                        Modifier.fillMaxWidth().paperClip(RoundedCornerShape(12.dp)).clickable(enabled = !com.aurora.music.data.isImportedSongId(e.songId)) { onPlay(e.songId) }.padding(horizontal = pageSide(16.dp), vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(e.artworkUrl, accentFor(e.songId), Modifier.size(48.dp), corner = 10.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(e.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(e.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (onShowOnMap != null && located[e.songId]?.any { e.timestamp in it } == true) {
                            Icon(Icons.Filled.Place, appString(R.string.map_show_on_map), tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable { onShowOnMap(e.songId, e.timestamp) }.padding(10.dp))
                        }
                        Text(timeFmt.format(Date(e.timestamp)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
    today -> appString(R.string.text_today_24345a)
    today.minusDays(1) -> appString(R.string.text_yesterday_da2483)
    else -> dayHeading(date, today)
}

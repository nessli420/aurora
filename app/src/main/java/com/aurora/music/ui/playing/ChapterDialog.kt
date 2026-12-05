package com.aurora.music.ui.playing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.QueuedChapter
import com.aurora.music.data.SpokenSeek
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.formatTime

@Composable
internal fun ChapterDialog(chapters: List<QueuedChapter>, onSeek: (SpokenSeek) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(appString(R.string.spoken_chapters)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                itemsIndexed(chapters, key = { _, row -> row.chapter.startMs }) { index, row ->
                    Row(Modifier.fillMaxWidth().clickable { onSeek(row.target); onClose() }.padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.chapter.title.ifBlank { appString(R.string.spoken_chapter_number, index + 1) }, Modifier.weight(1f))
                        Text(formatTime((row.chapter.startMs / 1000).toInt()), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(appString(R.string.text_close_bbfa77)) } },
    )
}

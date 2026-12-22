package com.aurora.music.ui.playing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.CommentDraft
import com.aurora.music.data.CommentTarget
import com.aurora.music.data.ServerType
import com.aurora.music.data.commentSourceName
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.theme.TextButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Holds the comment being written. [scope] outlives the sheet, so closing it doesn't stop one on its way. */
@Stable
class CommentWriter(private val scope: CoroutineScope) {
    var draft by mutableStateOf(CommentDraft())
        private set

    fun write(text: String, here: CommentTarget?) { draft = draft.write(text, here) }

    fun moveTo(there: CommentTarget) { draft = draft.moveTo(there) }

    /** [send] answers whether the comment was posted; one that wasn't stays for another try. */
    fun post(send: suspend (CommentTarget, String) -> Boolean) {
        val sent = draft
        val target = sent.target?.takeIf { sent.ready } ?: return
        draft = sent.copy(sending = true, failed = false)
        scope.launch {
            var posted = false
            try { posted = send(target, sent.text) } finally { draft = if (posted) CommentDraft() else sent.copy(failed = true) }
        }
    }

    fun closed() { if (!draft.sending && !draft.failed) draft = CommentDraft() }
}

/** The line to write a comment in. [source] is the service on screen when it takes comments; one started for another song says so. */
@Composable
internal fun CommentField(writer: CommentWriter, song: Song, source: ServerType?, positionSec: () -> Float, onPost: () -> Unit) {
    val draft = writer.draft
    val target = draft.target
    if (target == null && source == null) return
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        if (target != null && !target.sameAs(song, source)) Text("${target.song.title} · ${commentSourceName(target.source)}",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(draft.text, { text -> writer.write(text, source?.let { CommentTarget.at(song, it, (positionSec() * 1000).toLong()) }) },
                Modifier.weight(1f), singleLine = true,
                placeholder = { Text(if (source?.timedComments == true) appString(R.string.comment_hint, formatTime(positionSec().toInt())) else appString(R.string.comment_hint_untimed)) })
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onPost, enabled = draft.ready, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) { Text(appString(R.string.comment_post)) }
        }
    }
}

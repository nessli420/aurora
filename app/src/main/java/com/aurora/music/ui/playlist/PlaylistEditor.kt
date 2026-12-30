package com.aurora.music.ui.playlist

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurora.music.R
import com.aurora.music.data.CoverHome
import com.aurora.music.data.CoverImage
import com.aurora.music.data.ServerType
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.NameField
import com.aurora.music.ui.components.PlaylistPickerFrame
import com.aurora.music.ui.components.nameFieldOverhang
import com.aurora.music.ui.components.preview
import com.aurora.music.ui.components.rememberCoverPicker
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.ui.theme.themedCorner
import com.aurora.music.util.MotionTokens
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the editor opens with. [plainArt] is the cover the playlist has without one of the listener's own. */
internal class PlaylistDetails(val id: String, val name: String, val description: String, val art: String = "", val plainArt: String = "") {
    /** The words its account has: they can be saved while the cover is refused. */
    var saved: Pair<String, String> = name to description

    companion object {
        val Saver = listSaver<PlaylistDetails?, String>({ it?.run { listOf(id, name, description, art, plainArt, saved.first, saved.second) }.orEmpty() },
            { s -> PlaylistDetails(s[0], s[1], s[2], s[3], s[4]).apply { saved = s[5] to s[6] } })
    }
}

/** A new cover, or none any more. */
internal class CoverChange(val image: CoverImage?)

internal enum class EditProblem { DETAILS, COVER }

private class Picked(val image: CoverImage, val preview: ImageBitmap)

/** Name, description and cover of a playlist. [coverHome] says where a cover would go, null when it can't get one now. */
@Composable
internal fun PlaylistEditor(playlist: PlaylistDetails, coverHome: suspend () -> CoverHome?, onSave: suspend (name: String, description: String, cover: CoverChange?) -> EditProblem?,
                            onDismiss: () -> Unit, picker: @Composable (onPicked: (suspend () -> CoverImage) -> Unit) -> () -> Unit = { rememberCoverPicker(it) }) {
    var name by rememberSaveable { mutableStateOf(playlist.name) }
    var description by rememberSaveable { mutableStateOf(playlist.description) }
    var picked by remember { mutableStateOf<Picked?>(null) }
    var removed by rememberSaveable { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    // right after a start the account can take a moment
    val home by produceState<CoverHome?>(null) {
        var tries = 10
        while (value == null && tries-- > 0) { value = coverHome(); if (value == null) delay(1_000) }
    }
    val scope = rememberCoroutineScope()

    val pick = picker { read ->
        reading = true
        problem = null
        scope.launch {
            try {
                picked = withContext(Dispatchers.IO) { read().let { Picked(it, it.preview()) } }
                removed = false
            } catch (stopped: CancellationException) { throw stopped
            } catch (failure: Exception) { problem = failure.message ?: appString(R.string.text_cannot_read_this_image_9a45ce)
            } finally { reading = false }
        }
    }
    fun save() {
        if (name.isBlank() || saving || reading) return
        saving = true
        problem = null
        scope.launch {
            try {
                val cover = picked?.let { CoverChange(it.image) } ?: if (removed) CoverChange(null) else null
                when (onSave(name.trim(), description.trim(), cover)) {
                    null -> onDismiss()
                    EditProblem.DETAILS -> problem = appString(R.string.playlist_update_failed)
                    EditProblem.COVER -> problem = coverProblem(home?.takeUnless { it.stays }?.service)
                }
            } finally { saving = false }
        }
    }

    val busy = saving || reading
    val cover: @Composable (Modifier) -> Unit = { modifier ->
        EditorCover(playlist, picked?.preview, removed, reading, onClick = pick.takeIf { home != null && !busy }, modifier)
    }
    val coverActions: @Composable () -> Unit = {
        home?.let { place ->
            CoverActions(place, fresh = picked != null || removed, own = place.removable, any = playlist.art.isNotBlank(), enabled = !busy, onPick = pick,
                onRemove = { removed = true; problem = null }, onUndo = { picked = null; removed = false; problem = null })
        }
    }
    val fields: @Composable (Modifier) -> Unit = { words ->
        val shape = paperSquare(RoundedCornerShape(16.dp))
        NameField(name, { name = it; problem = null }, appString(R.string.text_playlist_name_544f75), ::save, Modifier.fillMaxWidth(), enabled = !saving, shape = shape)
        NameField(description, { description = it; problem = null }, appString(R.string.playlist_description_optional), {}, words.fillMaxWidth().padding(top = 12.dp),
            enabled = !saving, shape = shape, lines = 3..5)
        AnimatedVisibility(problem != null, enter = fadeIn(Motion.enter()) + expandVertically(Motion.enter()), exit = fadeOut(Motion.exit()) + shrinkVertically(Motion.exit())) {
            // the words stay while they fade
            val words = remember { mutableStateOf("") }.apply { problem?.let { value = it } }
            Text(words.value, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
        }
    }

    PlaylistPickerFrame(busy = saving, onDismiss = onDismiss, maxWidth = 720.dp) {
        BoxWithConstraints(Modifier.weight(1f, fill = false)) {
            val wide = maxWidth >= 520.dp
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                Text(appString(R.string.text_edit_playlist_1528d5), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 20.dp))
                if (wide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        Column(Modifier.width(224.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            cover(Modifier.padding(top = nameFieldOverhang()).size(224.dp))
                            coverActions()
                        }
                        Column(Modifier.weight(1f)) { fields(Modifier.heightIn(min = 168.dp)) }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(8.dp, Alignment.End), Alignment.CenterVertically) {
                        TextButton(onDismiss, enabled = !saving) { Text(appString(R.string.text_cancel_77dfd2)) }
                        SaveButton(saving, enabled = name.isNotBlank() && !busy, Modifier, ::save)
                    }
                } else {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        cover(Modifier.size(208.dp))
                        coverActions()
                    }
                    Column(Modifier.padding(top = 16.dp)) { fields(Modifier) }
                    SaveButton(saving, enabled = name.isNotBlank() && !busy, Modifier.fillMaxWidth().padding(top = 22.dp).height(54.dp), ::save)
                }
            }
        }
    }
}

private fun coverProblem(service: ServerType?): String = when (service) {
    null -> appString(R.string.playlist_cover_failed_here)
    ServerType.YOUTUBE_MUSIC -> appString(R.string.playlist_cover_failed_youtube)
    else -> appString(R.string.playlist_cover_failed, service.label)
}

@Composable
private fun EditorCover(playlist: PlaylistDetails, picked: ImageBitmap?, removed: Boolean, reading: Boolean, onClick: (() -> Unit)?, modifier: Modifier) {
    val shape = paperSquare(RoundedCornerShape(themedCorner(20.dp)))
    val accent = Color(accentArgbFor(playlist.id))
    val label = appString(R.string.playlist_cover_choose)
    Box(modifier.paperClip(shape).border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .1f), shape)
        .then(if (onClick == null) Modifier else Modifier.pointerHoverIcon(PointerIcon.Hand).pressClickable(onClickLabel = label, role = Role.Button, onClick = onClick))
        .semantics { contentDescription = label }) {
        AnimatedContent(picked to removed, transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) using null }, label = "playlistCover") { (image, gone) ->
            val art = if (gone) playlist.plainArt else playlist.art
            when {
                image != null -> Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Artwork(art, accent, Modifier.fillMaxSize(), corner = 0.dp)
                    if (art.isBlank()) Text(playlist.name.trim().take(1).uppercase(), color = MaterialTheme.colorScheme.onSurface, fontSize = 64.sp, fontWeight = FontWeight.Black)
                }
            }
        }
        if (reading) CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), strokeWidth = 3.dp)
    }
}

@Composable
private fun CoverActions(home: CoverHome, fresh: Boolean, own: Boolean, any: Boolean, enabled: Boolean, onPick: () -> Unit, onRemove: () -> Unit, onUndo: () -> Unit) {
    FlowRow(Modifier.padding(top = 8.dp), Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
        TextButton(onPick, enabled = enabled) {
            Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.padding(end = 8.dp).size(20.dp))
            Text(appString(if (any || fresh) R.string.playlist_cover_change else R.string.playlist_cover_add))
        }
        if (fresh) TextButton(onUndo, enabled = enabled) { Text(appString(R.string.text_undo_39fc72)) }
        else if (own) {
            val label = appString(R.string.playlist_cover_remove)
            TextButton(onRemove, enabled = enabled) { Text(appString(R.string.text_remove_e96390), Modifier.semantics { contentDescription = label }, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    val service = home.service?.label
    Text(when {
        service == null -> appString(R.string.playlist_cover_here)
        home.stays -> appString(R.string.playlist_cover_kept, service)
        else -> appString(R.string.playlist_cover_service, service)
    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
private fun SaveButton(saving: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = 44.dp), enabled = enabled, shape = paperSquare(RoundedCornerShape(18.dp))) {
        AnimatedContent(saving, transitionSpec = { fadeIn(Motion.enter(MotionTokens.FAST)) togetherWith fadeOut(Motion.exit(MotionTokens.INSTANT)) using null },
            contentAlignment = Alignment.Center, label = "savePlaylist") { busy ->
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text(appString(R.string.text_save_efc007), fontWeight = FontWeight.SemiBold)
        }
    }

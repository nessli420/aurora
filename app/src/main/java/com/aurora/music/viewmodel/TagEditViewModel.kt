package com.aurora.music.viewmodel

import com.aurora.music.localization.appString
import com.aurora.music.R

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.AuroraApplication
import com.aurora.music.data.AudioTags
import com.aurora.music.data.remote.MetadataMatch
import com.aurora.music.data.tagFileOf
import com.aurora.music.util.tryLoad
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.async

data class TagEditState(
    val loading: Boolean = true,
    // the song's own tags could not be read, so there is nothing that is safe to edit
    val failed: Boolean = false,
    val songId: String = "",
    val path: String = "",
    val artUrl: String = "",
    val tags: AudioTags = AudioTags(),
    val matching: Boolean = false,
    val matches: List<MetadataMatch> = emptyList(),
    val matchError: String? = null,
    val pickedCoverUrl: String = "",
    val identifying: Boolean = false,
    val durationSec: Int = 0,
    val localFile: Boolean = false,
    // the media row a local file is written through
    val uri: String = "",
    // the tags the editor was opened with
    val before: AudioTags = AudioTags(),
)

class TagEditViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as AuroraApplication).container
    private val _state = MutableStateFlow(TagEditState())
    val state: StateFlow<TagEditState> = _state.asStateFlow()

    private var loaded: String? = null

    fun load(songId: String) {
        if (songId == loaded) return
        loaded = songId
        _state.update { it.copy(loading = true, failed = false) }
        viewModelScope.launch {
            val song = tryLoad { container.repository.songFor(songId) }.getOrNull()
            val path = song?.path.orEmpty()
            val uri = song?.let(::tagFileOf).orEmpty()
            val localFile = uri.isNotEmpty()
            // server item reads full current metadata so unsurfaced fields aren't wiped on save
            val sourceTags = if (localFile) {
                if (path.isNotBlank()) container.tagEditor.read(path) else null
            } else {
                tryLoad { container.repository.readMetadata(songId) }.getOrNull()
            }
            // a form without them would empty the other fields when it is saved
            if (sourceTags == null && !localFile) {
                loaded = null
                _state.update { it.copy(loading = false, failed = true) }
                return@launch
            }
            val tags = sourceTags ?: AudioTags(
                title = song?.title.orEmpty(),
                artist = song?.artist.orEmpty(),
                album = song?.album.orEmpty(),
            )
            _state.update {
                it.copy(loading = false, songId = songId, path = path, artUrl = song?.artworkUrl.orEmpty(), tags = tags, durationSec = song?.durationSec ?: 0, localFile = localFile,
                    uri = uri, before = tags)
            }
        }
    }

    fun edit(transform: (AudioTags) -> AudioTags) = _state.update { it.copy(tags = transform(it.tags)) }

    fun matchOnline() {
        val t = _state.value.tags
        _state.update { it.copy(matching = true, matchError = null, matches = emptyList()) }
        viewModelScope.launch {
            val (known, more) = kotlinx.coroutines.coroutineScope {
                val extensions = async { container.extensions.metadata(t.title, t.artist, t.album) }
                val known = try { container.musicBrainz.search(t.title, t.artist, t.album) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { null }
                known to extensions.await()
            }
            val results = known.orEmpty() + more
            _state.update {
                it.copy(matching = false, matches = results, matchError = when {
                    results.isNotEmpty() -> null
                    known == null -> appString(R.string.text_could_not_search_this_source_try_again_a811fe)
                    else -> appString(R.string.text_no_matches_found_a68d28)
                })
            }
        }
    }

    fun identify() {
        val path = _state.value.path
        if (path.isBlank()) return
        _state.update { it.copy(identifying = true, matchError = null, matches = emptyList()) }
        val durationSec = _state.value.durationSec
        viewModelScope.launch {
            val fingerprint = runCatching { container.acoustId.fingerprint(path) }.getOrNull()
            com.aurora.music.util.AppLog.d("AuroraFp", "fingerprint(${com.aurora.music.util.AppLog.name(path.substringAfterLast('/'))}) len=${fingerprint?.length ?: -1}")
            when {
                fingerprint == null -> _state.update { it.copy(identifying = false, matchError = appString(R.string.text_couldn_t_fingerprint_this_file_ccbec4)) }
                !container.acoustId.configured -> _state.update {
                    it.copy(identifying = false, matchError = appString(R.string.text_fingerprint_ready_chars_add_an_acoustid_api_key_to_fetch_matches_1b57d9, (fingerprint.length)))
                }
                else -> {
                    val results = runCatching { container.acoustId.lookup(fingerprint, durationSec) }.getOrDefault(emptyList())
                    _state.update {
                        it.copy(identifying = false, matches = results, matchError = if (results.isEmpty()) appString(R.string.text_no_acoustid_match_a72740) else null)
                    }
                }
            }
        }
    }

    fun applyMatch(m: MetadataMatch) = _state.update {
        it.copy(
            tags = it.tags.copy(
                title = m.title.ifBlank { it.tags.title },
                artist = m.artist.ifBlank { it.tags.artist },
                album = m.album.ifBlank { it.tags.album },
                year = m.year.ifBlank { it.tags.year },
                trackNumber = m.trackNumber.ifBlank { it.tags.trackNumber },
            ),
            // a server is only sent the text, so its songs must not show a cover as staged
            pickedCoverUrl = if (it.localFile) m.coverUrl else "",
            matches = emptyList(),
        )
    }
}

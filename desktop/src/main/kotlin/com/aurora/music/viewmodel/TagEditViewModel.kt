package com.aurora.music.viewmodel

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.data.AudioTags
import com.aurora.music.data.localFileOf
import com.aurora.music.data.isPartOfFile
import com.aurora.music.data.remote.MetadataMatch
import com.aurora.music.util.tryLoad
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
)

class TagEditViewModel(private val container: DesktopContainer) : ViewModel() {
    private val _state = MutableStateFlow(TagEditState())
    val state: StateFlow<TagEditState> = _state.asStateFlow()

    private var loaded: String? = null

    fun load(songId: String) {
        if (songId == loaded) return
        loaded = songId
        _state.update { it.copy(loading = true, failed = false) }
        viewModelScope.launch {
            val song = tryLoad { container.repository.songFor(songId) }.getOrNull()
            // a track of a cue sheet or a disc image shares its file with the whole album
            val localFile = song?.streamUrl?.let { it.startsWith("file:") && !isPartOfFile(it) } == true
            // a path a server names is only shown, what gets opened is the file that plays here
            val path = song?.path?.takeIf { it.isNotBlank() }?.let { if (localFile) localFileOf(song)?.path else it }.orEmpty()
            // server item reads full current metadata so unsurfaced fields aren't wiped on save
            val sourceTags = if (localFile) {
                if (path.isNotBlank()) container.tagEditor.read(path) else null
            } else {
                tryLoad { container.repository.readMetadata(songId) }.getOrNull()
            }
            // a form without them would empty the other fields when it is saved
            if (sourceTags == null) {
                loaded = null
                _state.update { it.copy(loading = false, failed = true) }
                return@launch
            }
            _state.update {
                it.copy(loading = false, songId = songId, path = path, artUrl = song?.artworkUrl.orEmpty(), tags = sourceTags, durationSec = song?.durationSec ?: 0, localFile = localFile)
            }
        }
    }

    fun edit(transform: (AudioTags) -> AudioTags) = _state.update { it.copy(tags = transform(it.tags)) }

    fun matchOnline() {
        val t = _state.value.tags
        _state.update { it.copy(matching = true, matchError = null, matches = emptyList()) }
        viewModelScope.launch {
            val results = try { container.musicBrainz.search(t.title, t.artist, t.album) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { null }
            _state.update {
                it.copy(matching = false, matches = results.orEmpty(), matchError = when {
                    results == null -> appString(R.string.text_could_not_search_this_source_try_again_a811fe)
                    results.isEmpty() -> appString(R.string.text_no_matches_found_a68d28)
                    else -> null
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

package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.R
import com.aurora.music.data.ProcessingPresetLibrary
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.desktop.ui.FilePickers
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.diagnostics.ComparisonActions
import com.aurora.music.ui.diagnostics.ComparisonContent
import com.aurora.music.ui.diagnostics.report
import com.aurora.music.viewmodel.ComparisonViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ComparisonScreen(contentPadding: PaddingValues, onBack: () -> Unit,
    onOpenPresets: () -> Unit, currentSong: Song? = null, model: ComparisonViewModel) {
    val container = LocalDesktopContainer.current
    val playing = currentSong?.takeIf { it.id.isNotEmpty() }
    val currentSource = if (playing != null) CURRENT else ""
    val currentTitle = playing?.let { "${it.title} · ${it.artist}" }.orEmpty()
    val loaded by container.settingsStore.processingPresetLibrary.collectAsStateWithLifecycle<ProcessingPresetLibrary?>(null)
    val state by model.state.collectAsStateWithLifecycle()
    var source by rememberSaveable { mutableStateOf(currentSource) }
    var sourceLabel by rememberSaveable { mutableStateOf(currentTitle) }
    var exported by remember(state.result) { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(model) { onDispose { model.stop() } }
    // the song that plays can change or end while this page is open
    val song = if (source == CURRENT) currentTitle else sourceLabel
    ComparisonContent(contentPadding, state, loaded, song, current = currentTitle.takeIf { playing != null && source != CURRENT }, exported = exported, converts = true,
        actions = ComparisonActions(
            pickSong = {
                FilePickers.openFile(appString(R.string.text_choose_audio_ea6db7))?.let { file ->
                    source = file.path
                    sourceLabel = file.name
                }
            },
            useCurrent = { source = currentSource; sourceLabel = currentTitle },
            start = { a, b, seconds, blind ->
                val stream = if (source != CURRENT) ResolvedStream(desktopFileUri(source)) else playing?.let(container::sourceFor)
                if (stream != null) model.start(stream, if (source != CURRENT) source else playing?.id.orEmpty(), seconds, a, b, blind)
            },
            stop = { model.stop() }, select = model::select, guess = model::guess,
            export = {
                val target = FilePickers.saveFile(appString(R.string.text_export_result_efc657), "aurora-abx.txt")
                if (target != null) {
                    val report = state.report()
                    scope.launch { exported = runCatching { withContext(Dispatchers.IO) { target.writeText(report) } }.isSuccess }
                }
            },
            openPresets = onOpenPresets, back = { model.stop(); onBack() }))
}

private const val CURRENT = "current-track"

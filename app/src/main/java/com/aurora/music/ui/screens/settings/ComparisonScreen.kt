package com.aurora.music.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.ProcessingPresetLibrary
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.launchOrTell
import com.aurora.music.ui.diagnostics.ComparisonActions
import com.aurora.music.ui.diagnostics.ComparisonContent
import com.aurora.music.ui.diagnostics.report
import com.aurora.music.viewmodel.ComparisonViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ComparisonScreen(contentPadding: PaddingValues, onBack: () -> Unit,
    onOpenPresets: () -> Unit, currentSource: String = "", currentTitle: String = "",
    model: ComparisonViewModel = viewModel()) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val store = (context.applicationContext as AuroraApplication).container.settingsStore
    val loaded by store.processingPresetLibrary.collectAsStateWithLifecycle<ProcessingPresetLibrary?>(null)
    val state by model.state.collectAsStateWithLifecycle()
    var source by rememberSaveable { mutableStateOf(currentSource) }
    var sourceLabel by rememberSaveable { mutableStateOf(currentTitle) }
    var exported by remember(state.result) { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            source = uri.toString()
            sourceLabel = appString(R.string.text_selected_audio_file_fd51b5)
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val report = state.report()
            scope.launch {
                exported = runCatching {
                    withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(report) } }
                }.isSuccess
            }
        }
    }
    DisposableEffect(owner, model) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) model.stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); model.stop() }
    }
    ComparisonContent(contentPadding, state, loaded, song = if (source.isBlank()) "" else sourceLabel.ifBlank { source },
        current = currentTitle.takeIf { currentSource.isNotBlank() && source != currentSource }, exported = exported, converts = false,
        actions = ComparisonActions(
            pickSong = { pick.launchOrTell(context, arrayOf("audio/*")) },
            useCurrent = { source = currentSource; sourceLabel = currentTitle },
            start = { a, b, seconds, blind -> model.start(Uri.parse(source), seconds, a, b, blind) },
            stop = { model.stop() }, select = model::select, guess = model::guess,
            export = { export.launchOrTell(context, "aurora-abx.txt") },
            openPresets = onOpenPresets, back = { model.stop(); onBack() }))
}

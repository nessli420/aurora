package com.aurora.music.ui.explore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aurora.music.R
import com.aurora.music.explore.ExploreModel
import com.aurora.music.explore.GenrePage
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// lives as long as its page can be gone back to, so coming back from an album finds the page as it was
private class ShelvesPage : ViewModel() {
    var page by mutableStateOf<GenrePage?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var loading: Job? = null

    fun load(ask: suspend () -> GenrePage) {
        if (page != null || loading?.isActive == true) return
        failed = false
        loading = viewModelScope.launch {
            try { page = ask() } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
        }
    }
}

/** One genre on every source, or when [params] is set one mood of the source that has them. */
@Composable
fun ExploreShelves(model: ExploreModel, host: ExploreHost, name: String, params: String, margin: Dp, gap: Dp, contentPadding: PaddingValues, modifier: Modifier = Modifier, header: (@Composable () -> Unit)? = null) {
    val shown = viewModel { ShelvesPage() }
    val ask: suspend () -> GenrePage = { if (params.isEmpty()) model.genre(name) else GenrePage(emptyList(), model.category(params).sections) }
    LaunchedEffect(name, params) { shown.load(ask) }
    LifecycleStartEffect(host.previews) { onStopOrDispose { host.previews.stop() } }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = maxWidth - margin * 2
        LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(gap)) {
            if (header != null) item(key = "header") { Box(Modifier.padding(horizontal = margin)) { header() } }
            val page = shown.page
            when {
                shown.failed -> item(key = "failed") {
                    EmptyState(Icons.Filled.CloudOff, appString(R.string.discovery_explore_failed), action = appString(R.string.text_try_again_042c86), onAction = { shown.load(ask) })
                }
                page == null -> item(key = "loading") { LoadingState(Modifier.height(320.dp)) }
                page.yours.isEmpty() && page.sections.isEmpty() -> item(key = "empty") { EmptyState(Icons.Outlined.Explore, appString(R.string.explore_genre_empty, name)) }
                else -> {
                    if (page.yours.isNotEmpty()) item(key = "yours") {
                        Column(Modifier.padding(horizontal = margin)) {
                            host.SectionTitle(appString(R.string.explore_genre_yours), null)
                            Spacer(Modifier.height(12.dp))
                            Columns(page.yours, width) { song ->
                                DiscoveryRow(host, song, song.artist, onPlay = { host.previews.stop(); host.play(page.yours, page.yours.indexOf(song)) })
                            }
                        }
                    }
                    page.sections.forEach { section -> item(key = "section:${section.id}") { host.shelf(section) } }
                }
            }
        }
    }
}

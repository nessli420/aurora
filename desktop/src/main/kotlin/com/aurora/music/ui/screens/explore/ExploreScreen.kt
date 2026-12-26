package com.aurora.music.ui.screens.explore

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.explore.ExploreModel
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.explore.ExploreHost
import com.aurora.music.ui.explore.ExploreList
import com.aurora.music.ui.explore.ExploreRefresh
import com.aurora.music.ui.explore.ExploreShelves
import com.aurora.music.ui.explore.exploreSubtitle
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.layout.PageMetrics

@Composable
fun ExploreScreen(model: ExploreModel, host: ExploreHost, online: Boolean, contentPadding: PaddingValues) {
    ExploreList(model, host, online, LocalPageGutter.current, PageMetrics.SectionGap, belowPage(contentPadding)) {
        val state by model.state.collectAsState()
        PageHeader(appString(R.string.discovery_explore), subtitle = exploreSubtitle(state)) { if (online) ExploreRefresh(model) }
    }
}

/** A genre on every source, or with [params] a mood of the source that has them. */
@Composable
fun ExploreShelvesScreen(model: ExploreModel, host: ExploreHost, name: String, params: String, contentPadding: PaddingValues, onBack: () -> Unit) {
    ExploreShelves(model, host, name, params, LocalPageGutter.current, PageMetrics.SectionGap, belowPage(contentPadding)) { PageHeader(name, onBack = onBack) }
}

private fun belowPage(contentPadding: PaddingValues) = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)

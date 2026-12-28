package com.aurora.music.ui.screens.explore

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.R
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.DigStage
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.explore.DigPage
import com.aurora.music.ui.explore.ExploreHost
import com.aurora.music.ui.explore.digSubtitle
import com.aurora.music.ui.theme.pageSide

@Composable
fun DigScreen(model: DigModel, host: ExploreHost, online: Boolean, contentPadding: PaddingValues, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    BackHandler(state.stage == DigStage.DECK || state.stage == DigStage.DIALS && !state.fromElsewhere) { model.back() }
    Page(appString(R.string.dig_title), digSubtitle(state), onBack = { if (!model.back()) onBack() }) {
        if (online) DigPage(model, host, pageSide(Margin), PaddingValues(top = 8.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp))
        else EmptyState(Icons.Filled.CloudOff, appString(R.string.dig_offline))
    }
}

package com.aurora.music.ui.screens.explore

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.explore.DigModel
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.explore.DigPage
import com.aurora.music.ui.explore.ExploreHost
import com.aurora.music.ui.explore.digSubtitle
import com.aurora.music.ui.layout.LocalPageGutter

@Composable
fun DigScreen(model: DigModel, host: ExploreHost, online: Boolean, contentPadding: PaddingValues, onBack: () -> Unit) {
    val state by model.state.collectAsState()
    val margin = LocalPageGutter.current
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = margin)) { PageHeader(appString(R.string.dig_title), subtitle = digSubtitle(state), onBack = { if (!model.back()) onBack() }) }
        if (online) DigPage(model, host, margin, PaddingValues(top = 12.dp, bottom = contentPadding.calculateBottomPadding() + 24.dp))
        else EmptyState(Icons.Filled.CloudOff, appString(R.string.dig_offline))
    }
}

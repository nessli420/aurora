package com.aurora.music.ui.screens.explore

import com.aurora.music.ui.theme.pageSide
import com.aurora.music.ui.components.LookTopBar
import com.aurora.music.ui.theme.isClassicLook
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.R
import com.aurora.music.explore.ExploreModel
import com.aurora.music.localization.appString
import com.aurora.music.ui.explore.ExploreHost
import com.aurora.music.ui.explore.ExploreList
import com.aurora.music.ui.explore.ExploreRefresh
import com.aurora.music.ui.explore.ExploreShelves
import com.aurora.music.ui.explore.exploreSubtitle
import com.aurora.music.ui.theme.paperClip

@Composable
fun ExploreScreen(model: ExploreModel, host: ExploreHost, online: Boolean, contentPadding: PaddingValues, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    Page(appString(R.string.discovery_explore), exploreSubtitle(state), onBack, action = { if (online) ExploreRefresh(model) }) {
        ExploreList(model, host, online, pageSide(Margin), SectionGap, belowPage(contentPadding))
    }
}

/** A genre on every source, or with [params] a mood of the source that has them. */
@Composable
fun ExploreShelvesScreen(model: ExploreModel, host: ExploreHost, name: String, params: String, contentPadding: PaddingValues, onBack: () -> Unit) {
    Page(name, null, onBack) { ExploreShelves(model, host, name, params, pageSide(Margin), SectionGap, belowPage(contentPadding)) }
}

internal val Margin = 16.dp
private val SectionGap = 28.dp

private fun belowPage(contentPadding: PaddingValues) = PaddingValues(top = 8.dp, bottom = contentPadding.calculateBottomPadding() + 24.dp)

@Composable
internal fun Page(title: String, subtitle: String?, onBack: () -> Unit, action: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(top = if (isClassicLook()) WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 0.dp)) {
        if (!isClassicLook()) LookTopBar(title, onBack, subtitle = subtitle) {
            action()
        }
        else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), Modifier.size(48.dp).paperClip(CircleShape).clickable(onClick = onBack).padding(12.dp))
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            action()
        }
        content()
    }
}

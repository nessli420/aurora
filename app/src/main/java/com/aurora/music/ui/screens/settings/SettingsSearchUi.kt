package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.theme.look
import com.aurora.music.ui.screens.home.spotSurface
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.aurora.music.ui.theme.pageSide
import androidx.compose.foundation.background
import com.aurora.music.ui.theme.paperClip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.SettingsSearch
import com.aurora.music.data.AppContainer
import com.aurora.music.data.ServerType
import com.aurora.music.data.SoundCloudSyncStatus
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.isLightsTheme

// one place a search can take you: a whole page or a single setting on it
internal data class SettingsSearchHit(val title: String, val subtitle: String, val page: String, val route: String?, val titleRes: Int, val isPage: Boolean)

@Composable
internal fun SettingsSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val rule = if (query.isEmpty()) colors.outline else colors.primary
    Row(
        modifier.fillMaxWidth().padding(horizontal = pageSide(12.dp), vertical = 6.dp)
            .then(when (look()) {
                com.aurora.music.data.PageLayout.CLASSIC -> Modifier.paperClip(RoundedCornerShape(50)).background(colors.surfaceContainerHigh)
                com.aurora.music.data.PageLayout.CONSOLE -> Modifier.spotSurface(MaterialTheme.shapes.small, outlined = true)
                com.aurora.music.data.PageLayout.DRIFT -> Modifier.drawBehind { drawRect(rule, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }
                com.aurora.music.data.PageLayout.SPOTLIGHT -> Modifier.paperClip(RoundedCornerShape(50)).background(colors.background.copy(alpha = 0.55f))
                else -> Modifier.paperClip(RoundedCornerShape(12.dp)).background(colors.onSurface.copy(alpha = 0.08f))
            })
            .padding(start = if (look() == com.aurora.music.data.PageLayout.DRIFT) 0.dp else 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).padding(vertical = 13.dp)) {
            if (query.isEmpty()) Text(appString(R.string.settings_search_hint), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
            BasicTextField(
                value = query, onValueChange = onQuery, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        AnimatedVisibility(query.isNotEmpty(), enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
            Icon(Icons.Filled.Close, appString(R.string.settings_search_clear), tint = colors.onSurfaceVariant,
                modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable { onQuery("") }.padding(10.dp))
        }
    }
}

// every page and setting in the current language, rebuilt when the language changes
@Composable
internal fun rememberSettingsSearchHits(container: AppContainer, simpleMode: Boolean): List<SettingsSearchHit> {
    val locale = LocalConfiguration.current.locales[0]
    val saved by container.settingsStore.savedSessions.collectAsStateWithLifecycle(initialValue = emptyList())
    val statuses by container.soundCloudSyncStatuses.collectAsStateWithLifecycle()
    val showVerification = saved.any { it.type == ServerType.SOUNDCLOUD && !it.isGuest &&
        statuses[it.userId] == SoundCloudSyncStatus.VERIFICATION_REQUIRED }
    val lights = isLightsTheme()
    return remember(locale, showVerification, simpleMode, lights) {
        val pages = SettingsDestinations.all.associate { it.route to it.label } + mapOf(
            Routes.SETTINGS_LANGUAGE to appString(R.string.language_title),
            Routes.SETTINGS_NAV_MENU to appString(R.string.nav_menu_title),
            Routes.SETTINGS_APPEARANCE_THEMES to appString(R.string.appearance_themes),
            Routes.SETTINGS_APPEARANCE_LIGHTS to appString(R.string.theme_lights_name),
            Routes.SETTINGS_APPEARANCE_LAYOUTS to appString(R.string.appearance_layouts),
            Routes.SETTINGS_APPEARANCE_TEXT to appString(R.string.appearance_text),
            Routes.SETTINGS_APPEARANCE_PLAYER to appString(R.string.text_player_e53407),
            Routes.SETTINGS_APPEARANCE_HOME to appString(R.string.appearance_home_library),
            Routes.SETTINGS_ARTIST_SEPARATORS to appString(R.string.text_artist_separators_4a3dc4),
            Routes.SETTINGS_HIDDEN_SONGS to appString(R.string.hidden_songs_title),
            Routes.SETTINGS_INTEGRATION_MUSICBRAINZ to "MusicBrainz",
        )
        val settingsTitle = appString(R.string.text_settings_c7f73b)
        val pageHits = SettingsDestinations.shown(simpleMode).map { SettingsSearchHit(it.label, it.description, settingsTitle, it.route, 0, isPage = true) }
        val shown = SettingsSearchIndex.shown(simpleMode, lights)
        val rows = if (showVerification) shown + SettingsSearchIndex.soundCloudVerification else shown
        val rowHits = rows.map { row ->
            SettingsSearchHit(appString(row.title), row.subtitle?.let { appString(it) }.orEmpty(),
                row.route?.let { pages[it] } ?: settingsTitle, row.route, row.title, isPage = false)
        }
        // a row titled like its own page adds nothing to the page result
        (pageHits + rowHits).distinctBy { "${it.title.lowercase()}|${it.route}" }
    }
}

@Composable
internal fun SettingsSearchResults(query: String, hits: List<SettingsSearchHit>, onOpen: (SettingsSearchHit) -> Unit) {
    val found = remember(query, hits) {
        SettingsSearch.rank(query, hits.map { SettingsSearch.Candidate(it, it.title, it.subtitle, it.page) })
    }
    if (found.isEmpty()) {
        EmptyState(Icons.Filled.Search, appString(R.string.settings_search_empty, query.trim()))
        return
    }
    SettingsGroup {
        found.forEachIndexed { i, hit ->
            if (i > 0) SettingsRowDivider()
            SettingsSearchRow(if (hit.isPage) Icons.Filled.Settings else Icons.Filled.Tune, hit) { onOpen(hit) }
        }
    }
}

@Composable
private fun SettingsSearchRow(icon: ImageVector, hit: SettingsSearchHit, onClick: () -> Unit) {
    // the page it lives on, then what it does
    val crumb = listOf(hit.page, hit.subtitle).filter { it.isNotBlank() }.joinToString(" › ")
    RowScaffold(icon, hit.title, crumb, onClick) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

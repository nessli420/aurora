package com.aurora.music.ui.screens.settings

import com.aurora.music.localization.localizedMediaType
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.localization.appString
import com.aurora.music.localization.appPlural
import com.aurora.music.R

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.DEFAULT_SOURCE_PRIORITY
import com.aurora.music.data.MERGE_NONE
import com.aurora.music.data.ServerType
import com.aurora.music.data.accountKey
import com.aurora.music.desktop.ui.FilePickers
import com.aurora.music.desktop.ui.LocalDesktopContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.aurora.music.ui.theme.Motion

private fun tierLabel(t: String) = when (t) {
    "local" -> appString(R.string.text_on_device_file_7d2f79)
    "downloaded" -> appString(R.string.text_downloaded_c61970)
    "stream" -> appString(R.string.text_stream_from_server_1f8520)
    else -> t
}
private fun tierSub(t: String) = when (t) {
    "local" -> appString(R.string.text_a_matching_file_in_your_device_s_music_library_691446)
    "downloaded" -> appString(R.string.text_a_track_downloaded_inside_the_app_8619cd)
    "stream" -> appString(R.string.plex_sources_stream_detail)
    else -> ""
}

@Composable
fun SourcesSettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit, onArtistSeparators: (() -> Unit)?, onHiddenSongs: () -> Unit) {
    val container = LocalDesktopContainer.current
    val store = container.settingsStore
    val library = container.folderLibrary
    val scope = rememberCoroutineScope()

    val folders by container.desktopSettings.musicFolders.collectAsStateWithLifecycle(initialValue = emptyList())
    val scan by library.scan.collectAsStateWithLifecycle()
    val revision by library.revision.collectAsStateWithLifecycle()
    val trackCount = remember(revision) { library.songs.size }
    LaunchedEffect(library) { runCatching { library.ensureLoaded() } }
    val preferLocal by store.preferLocalSources.collectAsStateWithLifecycle(initialValue = true)
    val priority by store.sourcePriority.collectAsStateWithLifecycle(initialValue = DEFAULT_SOURCE_PRIORITY)
    val unified by store.unifiedLibrary.collectAsStateWithLifecycle(initialValue = false)
    val mergeKeys by store.mergeSources.collectAsStateWithLifecycle(initialValue = emptySet())
    val mergeLocal by store.mergeLocal.collectAsStateWithLifecycle(initialValue = true)
    val activeLocal = store.session.collectAsStateWithLifecycle(initialValue = null).value?.type == ServerType.LOCAL
    val saved by store.savedSessions.collectAsStateWithLifecycle(initialValue = emptyList())
    val catalogue by store.catalogueMatch.collectAsStateWithLifecycle(initialValue = com.aurora.music.data.CatalogueMatchPrefs())

    val servers = remember(saved) {
        saved.filter { it.type.supportsMergedLibrary && it.type != ServerType.LOCAL }.distinctBy { it.accountKey() }
    }
    fun addFolder() {
        val picked = FilePickers.pickFolder(appString(R.string.text_add_music_folder_a083d8), folders.lastOrNull()?.let(::File)) ?: return
        scope.launch { container.desktopSettings.addMusicFolder(picked.absolutePath) }
    }

    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.text_library_sources_101221), onBack)
        SettingsList(contentPadding) {
            item { SettingsSectionTitle(appString(R.string.text_local_library_1c67cd)) }
            item {
                SettingsGroup {
                    folders.forEach { path ->
                        key(path) {
                            FolderRow(path) { scope.launch { container.desktopSettings.removeMusicFolder(path) } }
                            SettingsRowDivider()
                        }
                    }
                    SettingsNavRow(Icons.Filled.CreateNewFolder, appString(R.string.text_add_music_folder_a083d8),
                        subtitle = if (folders.isEmpty()) appString(R.string.text_choose_where_your_music_lives_on_this_pc_876bd8) else null, onClick = ::addFolder)
                    SettingsReveal(folders.isNotEmpty()) {
                        SettingsRowDivider()
                        SettingsNavRow(Icons.Filled.Refresh, appString(R.string.text_refresh_56e3ba),
                            subtitle = if (scan.running) "${scan.scanned} / ${scan.total}" else appPlural(R.plurals.track_count, trackCount)) {
                            if (!scan.running) container.scope.launch { runCatching { library.refresh() } }
                        }
                        SettingsReveal(scan.running) {
                            LinearProgressIndicator(
                                progress = { if (scan.total == 0) 0f else scan.scanned.toFloat() / scan.total },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (onArtistSeparators != null) {
                        SettingsRowDivider()
                        SettingsNavRow(Icons.Filled.TextFields, appString(R.string.text_artist_separators_4a3dc4), onClick = onArtistSeparators)
                    }
                }
            }

            item { SettingsGroup { SettingsNavRow(Icons.Filled.VisibilityOff, appString(R.string.hidden_songs_title), appString(R.string.hidden_songs_summary), onClick = onHiddenSongs) } }

            item { SettingsSectionTitle(appString(R.string.text_best_source_playback_8c92cb)) }
            item {
                SettingsGroup {
                    SettingsSwitchRow(
                        Icons.Filled.Smartphone, appString(R.string.text_prefer_local_copies_a74911),
                        appString(R.string.text_play_a_matching_on_device_or_downloaded_file_instead_of_streaming_6f069e), preferLocal,
                    ) { v -> scope.launch { store.setPreferLocalSources(v) } }
                }
            }
            item {
                Text(
                    appString(R.string.text_when_a_track_is_available_from_more_than_one_place_aurora_plays_i_99eef3) +
                        appString(R.string.text_source_below_that_has_it_reorder_to_taste_f0910c),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }
            itemsIndexed(priority) { idx, tier ->
                PriorityRow(
                    label = tierLabel(tier),
                    subtitle = tierSub(tier),
                    enabled = preferLocal,
                    canUp = idx > 0,
                    canDown = idx < priority.lastIndex,
                    onUp = { scope.launch { store.setSourcePriority(priority.swapped(idx, idx - 1)) } },
                    onDown = { scope.launch { store.setSourcePriority(priority.swapped(idx, idx + 1)) } },
                )
            }

            item { Spacer(Modifier.height(8.dp)) }
            item { SettingsSectionTitle(appString(R.string.text_unified_library_f888ae)) }
            item {
                SettingsGroup {
                    SettingsSwitchRow(
                        Icons.Filled.MergeType, appString(R.string.text_merge_all_sources_004b13),
                        appString(R.string.text_show_albums_artists_playlists_from_your_local_files_and_every_inc_4ea040), unified,
                    ) { v -> scope.launch { store.setUnifiedLibrary(v) } }
                }
            }
            item {
                SettingsReveal(unified) {
                    Text(
                        appString(R.string.text_included_in_the_unified_library_0ecc5b),
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 4.dp),
                    )
                    val noneSelected = mergeKeys == setOf(MERGE_NONE)
                    fun merged(s: com.aurora.music.data.Session) = !noneSelected && (mergeKeys.isEmpty() || s.accountKey() in mergeKeys)
                    val deviceIn = mergeLocal || activeLocal
                    // the merge always keeps one source, and the active local account keeps the device
                    val serversIn = servers.count(::merged)
                    SourceRow(appString(R.string.text_on_this_device_a7f962), appString(R.string.text_local_files_f4a889), included = deviceIn,
                        toggleable = !activeLocal && (!deviceIn || serversIn > 0)) { scope.launch { store.setMergeLocal(!deviceIn) } }
                    servers.forEach { s ->
                        val key = s.accountKey()
                        val included = merged(s)
                        SourceRow(s.typeLabel.localizedMediaType(), s.server.removePrefix("http://").removePrefix("https://"), included = included,
                            toggleable = deviceIn || !included || serversIn > 1) {
                            val current = when {
                                noneSelected -> emptySet()
                                mergeKeys.isEmpty() -> servers.map { it.accountKey() }.toSet()   // empty means all make explicit
                                else -> mergeKeys
                            }
                            val next = if (key in current) current - key else current + key
                            // empty re-reads as all so persist none-sentinel for local only
                            scope.launch { store.setMergeSources(if (next.isEmpty()) setOf(MERGE_NONE) else next) }
                        }
                    }
                    if (servers.isEmpty()) {
                        Text(
                            appString(R.string.plex_sources_empty_detail),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            item { SettingsSectionTitle(appString(R.string.catalogue_section)) }
            item {
                SettingsGroup {
                    SettingsSwitchRow(Icons.Filled.LibraryMusic, appString(R.string.catalogue_library_copies),
                        appString(R.string.catalogue_library_copies_summary), catalogue.useLibrary) { v ->
                        scope.launch { store.setCatalogueLibraryCopies(v) }
                    }
                    SettingsReveal(catalogue.useLibrary) {
                        SettingsRowDivider()
                        SegmentedRow(appString(R.string.catalogue_match), listOf(appString(R.string.catalogue_match_strict),
                            appString(R.string.catalogue_match_relaxed)), if (catalogue.relaxed) 1 else 0) { i ->
                            scope.launch { store.setCatalogueMatchRelaxed(i == 1) }
                        }
                        SettingsRowDivider()
                        SettingsSwitchRow(Icons.Filled.HighQuality, appString(R.string.catalogue_lossless_only),
                            appString(R.string.catalogue_lossless_only_summary), catalogue.losslessOnly) { v ->
                            scope.launch { store.setCatalogueLosslessOnly(v) }
                        }
                    }
                }
            }
            item {
                Text(
                    appString(if (catalogue.useLibrary) R.string.catalogue_note else R.string.catalogue_note_off),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }
    }
}

internal fun List<String>.swapped(a: Int, b: Int): List<String> {
    if (a !in indices || b !in indices) return this
    return toMutableList().also { val t = it[a]; it[a] = it[b]; it[b] = t }
}

@Composable
internal fun FolderRow(path: String, isFolder: (File) -> Boolean = File::isDirectory, onRemove: () -> Unit) {
    // a network drive that is switched off can take many seconds to say no
    val missing by produceState(false, path) { value = withContext(Dispatchers.IO) { !isFolder(File(path)) } }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Folder, null, tint = if (missing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(File(path).name.ifBlank { path }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(path, style = MaterialTheme.typography.bodySmall, color = if (missing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(
            Icons.Filled.Close, appString(R.string.text_remove_e96390),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(36.dp).paperClip(RoundedCornerShape(50)).pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onRemove).padding(8.dp),
        )
    }
}

@Composable
internal fun PriorityRow(label: String, subtitle: String, enabled: Boolean, canUp: Boolean, canDown: Boolean, onUp: () -> Unit, onDown: () -> Unit) {
    val alpha by animateFloatAsState(if (enabled) 1f else 0.4f, Motion.state(), label = "priorityAlpha")
    Box(Modifier.padding(vertical = 4.dp)) {
        SettingsGroup {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
                }
                Icon(
                    Icons.Filled.KeyboardArrowUp, appString(R.string.text_move_up_b4f57c),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled && canUp) 1f else 0.25f),
                    modifier = Modifier.size(40.dp).paperClip(RoundedCornerShape(50)).then(if (enabled && canUp) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                        .clickable(enabled = enabled && canUp, onClick = onUp).padding(8.dp),
                )
                Icon(
                    Icons.Filled.KeyboardArrowDown, appString(R.string.text_move_down_260ff8),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled && canDown) 1f else 0.25f),
                    modifier = Modifier.size(40.dp).paperClip(RoundedCornerShape(50)).then(if (enabled && canDown) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                        .clickable(enabled = enabled && canDown, onClick = onDown).padding(8.dp),
                )
            }
        }
    }
}

@Composable
private fun SourceRow(title: String, subtitle: String, included: Boolean, toggleable: Boolean, onToggle: () -> Unit) {
    Box(Modifier.padding(vertical = 4.dp)) {
        SettingsGroup {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(12.dp))
                SettingsToggle(included, enabled = toggleable) { onToggle() }
            }
        }
    }
}

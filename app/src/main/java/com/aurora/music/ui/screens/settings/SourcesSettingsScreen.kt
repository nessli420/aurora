package com.aurora.music.ui.screens.settings

import com.aurora.music.localization.localizedMediaType
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.localization.appString
import com.aurora.music.R
import com.aurora.music.BuildConfig
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.aurora.music.ui.theme.TextButton
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import com.aurora.music.data.SacdLibrary
import com.aurora.music.data.SacdLibraryEntry
import com.aurora.music.data.CueLibrary
import com.aurora.music.data.MusicFolderTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.data.DEFAULT_SOURCE_PRIORITY
import com.aurora.music.data.MERGE_NONE
import com.aurora.music.data.ServerType
import com.aurora.music.data.accountKey
import com.aurora.music.ui.components.rememberPermissionRequest
import com.aurora.music.ui.components.launchOrTell
import kotlinx.coroutines.launch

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
fun SourcesSettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit, onArtistSeparators: () -> Unit, onHiddenSongs: () -> Unit) {
    val ctx = LocalContext.current
    val container = remember { (ctx.applicationContext as AuroraApplication).container }
    val store = container.settingsStore
    val scope = rememberCoroutineScope()
    val sacd = remember { SacdLibrary(ctx) }
    var images by remember { mutableStateOf(emptyList<SacdLibraryEntry>()) }
    var importBusy by remember { mutableStateOf(false) }
    var importStatus by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sacd) { images = sacd.entries() }
    val importImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importBusy = true; importStatus = null
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val count = sacd.add(uri)
                container.localLibrary.refresh()
                images = sacd.entries()
                importStatus = appString(R.string.text_imported_tracks_45fc79, (count))
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                importStatus = failure.message ?: appString(R.string.text_image_could_not_be_imported_d64587)
            } finally { importBusy = false }
        }
    }

    val cue = remember { CueLibrary(ctx) }
    var cueFolders by remember { mutableStateOf(cue.folders()) }
    var cueBusy by remember { mutableStateOf(false) }
    var cueStatus by remember { mutableStateOf<String?>(null) }
    fun changeCueFolders(change: suspend () -> Unit, failed: Int) {
        scope.launch {
            cueBusy = true
            try {
                withContext(Dispatchers.IO) { change() }
                container.localLibrary.refresh()
                cueFolders = cue.folders()
                cueStatus = null
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                cueStatus = appString(failed)
            } finally { cueBusy = false }
        }
    }
    val pickCueFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) changeCueFolders({ container.folderGrants.addCue(uri) }, R.string.cue_folder_failed)
    }

    var rescanBusy by remember { mutableStateOf(false) }
    var rescanStatus by remember { mutableStateOf<String?>(null) }
    fun rescan() {
        if (rescanBusy) return
        scope.launch {
            rescanBusy = true
            rescanStatus = appString(R.string.rescan_running)
            try {
                val result = container.rescanLocalLibrary(full = true, force = true)
                rescanStatus = when {
                    result == null -> appString(R.string.rescan_failed)
                    result.changed -> appString(R.string.rescan_result, result.added, result.removed)
                    else -> appString(R.string.rescan_unchanged, result.total)
                }
            } finally { rescanBusy = false }
        }
    }
    val audioPermission = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO
        else android.Manifest.permission.READ_EXTERNAL_STORAGE
    val requestAudio = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) rescan() else rescanStatus = appString(R.string.rescan_permission)
    }

    val chosenFolders by store.localFolders.collectAsStateWithLifecycle(initialValue = emptySet())
    val excludedFolders by store.localExcludedFolders.collectAsStateWithLifecycle(initialValue = emptySet())
    var folderStatus by remember { mutableStateOf<String?>(null) }
    var grantRevision by remember { mutableStateOf(0) }
    val grantedFolders = remember(chosenFolders, grantRevision) {
        ctx.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri.toString() }
    }
    fun changeFolders(failed: Int, change: suspend () -> Unit) {
        scope.launch {
            try {
                change()
                folderStatus = null
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                folderStatus = appString(failed)
            }
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) changeFolders(R.string.cue_folder_failed) {
            container.addMusicFolder(uri)
            grantRevision++
        }
    }
    val pickExcluded = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) changeFolders(R.string.cue_folder_failed) {
            store.setLocalExcludedFolders(excludedFolders + MusicFolderTree.path(uri.toString()))
        }
    }
    fun useWholeDevice() = changeFolders(R.string.cue_folder_remove_failed) { container.folderGrants.useWholeDevice() }
    val requestWholeDevice = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) useWholeDevice() else folderStatus = appString(R.string.rescan_permission)
    }

    val preferLocal by store.preferLocalSources.collectAsStateWithLifecycle(initialValue = true)
    val priority by store.sourcePriority.collectAsStateWithLifecycle(initialValue = DEFAULT_SOURCE_PRIORITY)
    val unified by store.unifiedLibrary.collectAsStateWithLifecycle(initialValue = false)
    val mergeKeys by store.mergeSources.collectAsStateWithLifecycle(initialValue = emptySet())
    val mergeLocal by store.mergeLocal.collectAsStateWithLifecycle(initialValue = true)
    val activeLocal = store.session.collectAsStateWithLifecycle(initialValue = null).value?.type == ServerType.LOCAL
    // the device's files join only with leave to read them; leaving them out never asks
    val requestMergeLocal = rememberPermissionRequest(audioPermission) { granted ->
        if (granted) scope.launch { store.setMergeLocal(true) }
    }
    val catalogue by store.catalogueMatch.collectAsStateWithLifecycle(initialValue = com.aurora.music.data.CatalogueMatchPrefs())
    val saved by store.savedSessions.collectAsStateWithLifecycle(initialValue = emptyList())

    val servers = remember(saved) {
        saved.filter { it.type.supportsMergedLibrary && it.type != ServerType.LOCAL }.distinctBy { it.accountKey() }
    }

    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.text_library_sources_101221), onBack)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            item { SettingsSectionTitle(appString(R.string.text_local_library_1c67cd)) }
            item {
                SettingsGroup {
                    RowScaffold(null, appString(R.string.rescan_title), rescanStatus ?: appString(R.string.rescan_summary), onClick = if (rescanBusy) null else ({
                        scope.launch {
                            if (container.localLibrary.canReadLibrary()) rescan() else requestAudio.launch(audioPermission)
                        }
                    })) {
                        if (rescanBusy) androidx.compose.material3.CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp), strokeWidth = 2.dp)
                    }
                    if (BuildConfig.BUILD_TYPE == "sdCardTest") {
                        SettingsRowDivider()
                        SettingsNavRow(Icons.Filled.ContentCopy, appString(R.string.local_folders_copy_report)) {
                            scope.launch {
                                val clipboard = ctx.getSystemService(ClipboardManager::class.java) ?: return@launch
                                val report = container.localLibrary.scanReport()
                                clipboard.setPrimaryClip(ClipData.newPlainText(appString(R.string.local_folders_copy_report), report))
                                Toast.makeText(ctx, appString(R.string.local_folders_report_copied), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    RowScaffold(null, appString(R.string.text_artist_separators_4a3dc4), null, onClick = onArtistSeparators) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { importImage.launchOrTell(ctx, arrayOf("*/*")) }, enabled = !importBusy,
                        modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text(if (importBusy) appString(R.string.text_importing_820599) else appString(R.string.text_import_sacd_image_dd7548))
                    }
                    SettingsReveal(importStatus != null) {
                        Text(importStatus.orEmpty(), style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                    }
                    TextButton(onClick = { pickCueFolder.launchOrTell(ctx, null) }, enabled = !cueBusy, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text(appString(R.string.cue_add_folder))
                    }
                    Text(cueStatus ?: appString(R.string.cue_folder_summary), style = MaterialTheme.typography.bodySmall,
                        color = if (cueStatus != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp))
                }
            }
            items(images, key = { it.uri }) { image ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(image.name, style = MaterialTheme.typography.bodyMedium)
                        image.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(enabled = !importBusy, onClick = { scope.launch {
                        importBusy = true
                        try { sacd.remove(image.uri); container.localLibrary.refresh(); images = sacd.entries() }
                        catch (failure: Exception) {
                            if (failure is kotlinx.coroutines.CancellationException) throw failure
                            importStatus = appString(R.string.text_image_could_not_be_removed_f91668)
                        } finally { importBusy = false }
                    } }) { Text(appString(R.string.text_remove_e96390)) }
                }
            }
            items(cueFolders, key = { "cue:${it.uri}" }) { folder ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(folder.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(enabled = !cueBusy, onClick = { changeCueFolders({ container.folderGrants.removeCue(folder.uri) }, R.string.cue_folder_remove_failed) }) {
                        Text(appString(R.string.text_remove_e96390))
                    }
                }
            }

            item { SettingsSectionTitle(appString(R.string.local_folders_title)) }
            item {
                SettingsGroup {
                    Column(Modifier.selectableGroup()) {
                        ScopeRow(appString(R.string.local_folders_whole), appString(R.string.local_folders_whole_summary), chosenFolders.isEmpty()) {
                            if (ctx.checkSelfPermission(audioPermission) == android.content.pm.PackageManager.PERMISSION_GRANTED) useWholeDevice()
                            else requestWholeDevice.launch(audioPermission)
                        }
                        ScopeRow(appString(R.string.local_folders_chosen), appString(R.string.local_folders_chosen_summary), chosenFolders.isNotEmpty()) {
                            if (chosenFolders.isEmpty()) pickFolder.launchOrTell(ctx, null)
                        }
                    }
                    chosenFolders.sortedBy(MusicFolderTree::path).forEach { value ->
                        FolderRow(MusicFolderTree.path(value), onGrant = if (value in grantedFolders) null else ({
                            pickFolder.launchOrTell(ctx, MusicFolderTree.uri(value))
                        })) { changeFolders(R.string.cue_folder_remove_failed) { container.folderGrants.removeMusic(value) } }
                    }
                    if (chosenFolders.isNotEmpty()) TextButton(onClick = { pickFolder.launchOrTell(ctx, null) }, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text(appString(R.string.local_folders_add))
                    }
                    SettingsRowDivider()
                    TextButton(onClick = { pickExcluded.launchOrTell(ctx, null) }, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text(appString(R.string.local_folders_exclude))
                    }
                    excludedFolders.sorted().forEach { path -> FolderRow(path) { scope.launch { store.setLocalExcludedFolders(excludedFolders - path) } } }
                    Text(folderStatus ?: appString(R.string.local_folders_exclude_summary), style = MaterialTheme.typography.bodySmall,
                        color = if (folderStatus != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp))
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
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
            if (unified) {
                item { SettingsSectionTitle(appString(R.string.text_included_in_the_unified_library_0ecc5b)) }
                val noneSelected = mergeKeys == setOf(MERGE_NONE)
                fun merged(s: com.aurora.music.data.Session) = !noneSelected && (mergeKeys.isEmpty() || s.accountKey() in mergeKeys)
                val deviceIn = mergeLocal || activeLocal
                // the merge always keeps one source, and the active local account keeps the device
                val serversIn = servers.count(::merged)
                item {
                    SourceRow(appString(R.string.text_on_this_device_a7f962), appString(R.string.text_local_files_f4a889), included = deviceIn,
                        toggleable = !activeLocal && (!deviceIn || serversIn > 0)) {
                        if (deviceIn) scope.launch { store.setMergeLocal(false) }
                        else scope.launch {
                            if (container.localLibrary.canReadLibrary()) store.setMergeLocal(true) else requestMergeLocal()
                        }
                    }
                }
                items(servers.size) { i ->
                    val s = servers[i]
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
                    item {
                        Text(
                            appString(R.string.plex_sources_empty_detail),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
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
}

internal fun List<String>.swapped(a: Int, b: Int): List<String> {
    if (a !in indices || b !in indices) return this
    return toMutableList().also { val t = it[a]; it[a] = it[b]; it[b] = t }
}

@Composable
internal fun PriorityRow(label: String, subtitle: String, enabled: Boolean, canUp: Boolean, canDown: Boolean, onUp: () -> Unit, onDown: () -> Unit) {
    val alpha = if (enabled) 1f else 0.4f
    Box(Modifier.padding(vertical = 4.dp)) {
        SettingsGroup {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
                }
                Icon(
                    Icons.Filled.KeyboardArrowUp, appString(R.string.text_move_up_b4f57c),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled && canUp) 1f else 0.25f),
                    modifier = Modifier.size(40.dp).paperClip(RoundedCornerShape(50)).clickable(enabled = enabled && canUp, onClick = onUp).padding(8.dp),
                )
                Icon(
                    Icons.Filled.KeyboardArrowDown, appString(R.string.text_move_down_260ff8),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled && canDown) 1f else 0.25f),
                    modifier = Modifier.size(40.dp).paperClip(RoundedCornerShape(50)).clickable(enabled = enabled && canDown, onClick = onDown).padding(8.dp),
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

@Composable
private fun ScopeRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RadioButton(selected = selected, onClick = null)
    }
}

@Composable
private fun FolderRow(path: String, onGrant: (() -> Unit)? = null, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(path, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (onGrant != null) TextButton(onClick = onGrant) { Text(appString(R.string.local_folders_grant_access)) }
        TextButton(onClick = onRemove) { Text(appString(R.string.text_remove_e96390)) }
    }
}

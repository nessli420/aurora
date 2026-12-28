package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.theme.block
import com.aurora.music.ui.theme.paperFrame
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.leadTint
import com.aurora.music.ui.theme.isCoverLook
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.R
import com.aurora.music.localization.localizedSignalLabel

import androidx.compose.animation.AnimatedVisibility
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.pressClickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.NewReleases
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.diagnostics.diagnosticSummary
import androidx.compose.material.icons.filled.SwitchAccount
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    contentPadding: PaddingValues,
    username: String,
    server: String,
    avatarUrl: String = "",
    onBack: () -> Unit,
    onOpenPlayback: () -> Unit,
    onOpenOutput: () -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenConnect: () -> Unit,
    onOpenLoudness: () -> Unit,
    onOpenAdvancedAudio: () -> Unit,
    onOpenAlarm: () -> Unit,
    onOpenSignalPath: () -> Unit,
    onOpenEq: () -> Unit,
    onOpenVisualizer: () -> Unit,
    onOpenSonic: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenMerge: () -> Unit = {},
    onOpenDownloads: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenLyricsSettings: () -> Unit = {},
    onOpenLanguage: () -> Unit,
    onOpenGestures: () -> Unit,
    onOpenInsights: () -> Unit = {},
    onOpenIntegrations: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenBackup: () -> Unit,
    onLogout: () -> Unit,
    onReplayTour: () -> Unit = {},
    onOpenRoute: (String) -> Unit = {},
) {
    var query by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    val container = (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.aurora.music.AuroraApplication).container
    val session by container.settingsStore.session.collectAsStateWithLifecycle(initialValue = null)
    val simpleMode by container.settingsStore.simpleMode.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val appUpdate by container.appUpdater.state.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(container) { container.appUpdater.checkForUpdate() }
    val storage by container.storage.usage.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(container) { container.storage.refresh() }
    val signalPath by container.signalPath.collectAsStateWithLifecycle()
    val alarmSummary = alarmSettingsSummary()
    val signalSummary = if (!signalPath.active) appString(R.string.text_nothing_playing_13ae37) else buildList {
        add(signalPath.output.localizedSignalLabel().ifBlank { appString(R.string.text_output_unknown_ef4fdb) })
        if (signalPath.codec.isNotBlank()) add(signalPath.codec)
        if (signalPath.sampleRateHz > 0) add(appString(R.string.text_1f_khz_source_51278e).format(signalPath.sampleRateHz / 1000f))
    }.joinToString(" · ")
    val serverBadge = when (session?.type) {
        com.aurora.music.data.ServerType.LOCAL -> appString(R.string.text_local_9be340)
        com.aurora.music.data.ServerType.EXTENSION -> appString(R.string.text_extension_f88c4d)
        else -> session?.typeLabel ?: "Navidrome"
    }

    androidx.compose.runtime.CompositionLocalProvider(com.aurora.music.ui.components.LocalSettingsIndex provides true) {
    Column(Modifier.fillMaxWidth()) {
        // spotlight opens on one tinted slab that holds the title and the search
        val slab = look() == com.aurora.music.data.PageLayout.SPOTLIGHT
        val slabTint = leadTint()
        val slabShape = if (com.aurora.music.ui.theme.isPaperTheme()) MaterialTheme.shapes.large else RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp)
        Column(if (slab) Modifier.paperFrame(slabShape, { background(slabTint) }, slabTint).padding(bottom = 14.dp) else Modifier) {
            SettingsTopBar(
                appString(R.string.text_settings_c7f73b), onBack,
                showBack = !com.aurora.music.ui.layout.LocalWindowLayout.current.useNavigationRail,
            )
            SettingsSearchField(query, onQuery = { query = it })
        }
        LazyColumn(
            Modifier.fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
        ) {
            if (query.isNotBlank()) {
                item {
                    SettingsSearchResults(query, rememberSettingsSearchHits(container, simpleMode)) { hit ->
                        when {
                            hit.route != null -> onOpenRoute(hit.route)
                            hit.titleRes == R.string.onboarding_replay_title -> onReplayTour()
                            // the rest live on this page, so show it
                            else -> query = ""
                        }
                    }
                }
                return@LazyColumn
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = if (isClassicLook() || isCoverLook()) 12.dp else if (look() == com.aurora.music.data.PageLayout.DRIFT) 16.dp else pageSide(12.dp), vertical = 8.dp)
                        .block(RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainerHigh, edge = 8.dp, horizontal = 16.dp, vertical = 16.dp, press = Modifier.pressClickable(onClick = onOpenProfile)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(56.dp).paperClip(CircleShape)
                            .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (avatarUrl.isNotBlank()) {
                            com.aurora.music.ui.components.Artwork(avatarUrl, MaterialTheme.colorScheme.primary, Modifier.matchParentSize(), corner = 28.dp)
                        } else {
                            Text(username.take(2).uppercase().ifBlank { appString(R.string.text_me_b4d362) }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(username.ifBlank { appString(R.string.text_listener_37ea46) }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(appString(R.string.text_view_profile_b98795), style = MaterialTheme.typography.bodySmall, color = if (!isClassicLook()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(8.dp))
                    if (!isClassicLook()) Text(serverBadge, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    else Box(Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary).padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Text(serverBadge, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onPrimary, maxLines = 1)
                    }
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_library_accounts_e097be)) }
            item {
                SettingsGroup {
                    SettingsDestinationRow(Icons.Filled.SwitchAccount, SettingsDestinations.accounts, onClick = onOpenAccounts)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.MergeType, SettingsDestinations.sources, onClick = onOpenSources)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Movie, SettingsDestinations.merge, onClick = onOpenMerge)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Download, SettingsDestinations.storage,
                        if (storage.ready) appString(R.string.storage_summary, storageSize(storage.total)) else SettingsDestinations.storage.description, onClick = onOpenDownloads)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.AutoAwesome, SettingsDestinations.analysis, onClick = onOpenSonic)
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_audio_acdac2)) }
            item {
                SettingsGroup {
                    SettingsDestinationRow(Icons.Filled.PlayCircle, SettingsDestinations.playback, onClick = onOpenPlayback)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Devices, SettingsDestinations.output, onClick = onOpenOutput)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Devices, SettingsDestinations.network, onClick = onOpenNetwork)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Tune, SettingsDestinations.equalizer, onClick = onOpenEq)
                    val advanced: @Composable () -> Unit = {
                        SettingsRowDivider()
                        SettingsDestinationRow(Icons.Filled.VolumeUp, SettingsDestinations.loudness, onClick = onOpenLoudness)
                        SettingsRowDivider()
                        SettingsDestinationRow(Icons.Filled.Tune, SettingsDestinations.advancedAudio, onClick = onOpenAdvancedAudio)
                        SettingsRowDivider()
                        SettingsDestinationRow(Icons.Filled.Route, SettingsDestinations.signalPath, signalSummary, onClick = onOpenSignalPath)
                    }
                    // console's grid needs each row on its own
                    if (look() == com.aurora.music.data.PageLayout.CONSOLE) { if (!simpleMode) advanced() }
                    else AnimatedVisibility(
                        visible = !simpleMode,
                        enter = expandVertically(animationSpec = Motion.enter()) + fadeIn(animationSpec = Motion.enter()),
                        exit = shrinkVertically(animationSpec = Motion.exit()) + fadeOut(animationSpec = Motion.exit()),
                    ) {
                        Column { advanced() }
                    }
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_timers_841cd0)) }
            item {
                SettingsGroup {
                    SettingsDestinationRow(Icons.Filled.Alarm, SettingsDestinations.alarm, alarmSummary, onClick = onOpenAlarm)
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_appearance_controls_76f34d)) }
            item {
                SettingsGroup {
                    SettingsNavRow(Icons.Filled.Language,
                        androidx.compose.ui.res.stringResource(com.aurora.music.R.string.language_title),
                        subtitle = when (androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().get(0)?.language) {
                            "ru" -> "Русский"
                            "tr" -> "Türkçe"
                            "es" -> "Español"
                            "fr" -> "Français"
                            "zh" -> "简体中文"
                            "pt" -> "Português"
                            "hi" -> "हिन्दी"
                            "ur" -> "اردو"
                            "de" -> "Deutsch"
                            "it" -> "Italiano"
                            "nl" -> "Nederlands"
                            "pl" -> "Polski"
                            "in", "id" -> "Bahasa Indonesia"
                            "ja" -> "日本語"
                            "ko" -> "한국어"
                            "ar" -> "العربية"
                            "en" -> "English"
                            else -> androidx.compose.ui.res.stringResource(com.aurora.music.R.string.language_system)
                        }, onClick = onOpenLanguage)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Palette, SettingsDestinations.appearance, onClick = onOpenAppearance)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Lyrics, SettingsDestinations.lyrics, onClick = onOpenLyricsSettings)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.GraphicEq, SettingsDestinations.visualizer, onClick = onOpenVisualizer)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.TouchApp, SettingsDestinations.gestures, onClick = onOpenGestures)
                }
            }

            item { SettingsSectionTitle(appString(R.string.copy_section)) }
            item {
                SettingsGroup {
                    SettingsDestinationRow(Icons.Filled.Devices, SettingsDestinations.connect, onClick = onOpenConnect)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.SwapHoriz, SettingsDestinations.copy, onClick = { onOpenRoute(Routes.SETTINGS_COPY) })
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_connections_8f3509)) }
            item {
                SettingsGroup {
                    SettingsDestinationRow(Icons.Filled.Extension, SettingsDestinations.integrations, onClick = onOpenIntegrations)
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_app_data_4d9bf9)) }
            item {
                SettingsGroup {
                    SettingsSwitchRow(Icons.Filled.CheckCircle, appString(R.string.simple_mode),
                        appString(R.string.simple_mode_description), simpleMode) { enabled ->
                        scope.launch { container.settingsStore.setSimpleMode(enabled) }
                    }
                    SettingsRowDivider()
                    SettingsNavRow(Icons.Filled.PlayCircle, appString(R.string.onboarding_replay_title),
                        subtitle = appString(R.string.onboarding_replay_body), onClick = onReplayTour)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.NewReleases, SettingsDestinations.whatsNew,
                        onClick = { onOpenRoute(Routes.SETTINGS_WHATS_NEW) })
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Lock, SettingsDestinations.permissions, onClick = onOpenPermissions)
                    SettingsRowDivider()
                    val insights by container.settingsStore.insightsPrefs.collectAsStateWithLifecycle(com.aurora.music.data.InsightsPrefs())
                    SettingsDestinationRow(Icons.Filled.Insights, SettingsDestinations.insights,
                        if (insights.enabled) appString(R.string.text_on_e0049a) else SettingsDestinations.insights.description, onClick = onOpenInsights)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.History, SettingsDestinations.historyImport,
                        onClick = { onOpenRoute(Routes.SETTINGS_HISTORY_IMPORT) })
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Backup, SettingsDestinations.backup, onClick = onOpenBackup)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Info, SettingsDestinations.about,
                        if (appUpdate.updateAvailable) appString(R.string.text_update_available_6d5dfc, (appUpdate.release?.tag))
                        else appString(R.string.text_version_app_updates_ebf387, (com.aurora.music.BuildConfig.VERSION_NAME)), onClick = onOpenAbout)
                }
            }

            item { SettingsSectionTitle(appString(R.string.diag_section)) }
            item {
                SettingsGroup {
                    SettingsDestinationRow(Icons.Filled.BugReport, SettingsDestinations.diagnosticRun,
                        diagnosticSummary(container.diagnostics.recorder) ?: SettingsDestinations.diagnosticRun.description, onClick = { onOpenRoute(Routes.SETTINGS_DIAGNOSTIC_RUN) })
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Description, SettingsDestinations.diagnosticLogs, onClick = { onOpenRoute(Routes.SETTINGS_DIAGNOSTIC_LOGS) })
                }
            }

            item {
                Spacer(Modifier.height(20.dp))
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = pageSide(16.dp)).paperClip(if (look() == com.aurora.music.data.PageLayout.CONSOLE) MaterialTheme.shapes.small else RoundedCornerShape(50))
                        .background(if (!isClassicLook()) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = onLogout).padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.Logout, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(appString(R.string.text_log_out_6e78c9), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    }
}

// stored values land just after a page opens, so nothing animates until it has settled
@Composable
internal fun rememberSettled(): Boolean {
    var settled by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(com.aurora.music.util.MotionTokens.STANDARD.toLong()); settled = true }
    return settled
}

// a block a switch or choice reveals: grows and fades in, leaves faster
@Composable
internal fun SettingsReveal(visible: Boolean, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val settled = rememberSettled()
    AnimatedVisibility(
        visible = visible,
        enter = if (settled) expandVertically(animationSpec = Motion.enter()) + fadeIn(animationSpec = Motion.enter()) else androidx.compose.animation.EnterTransition.None,
        exit = if (settled) shrinkVertically(animationSpec = Motion.exit()) + fadeOut(animationSpec = Motion.exit()) else androidx.compose.animation.ExitTransition.None,
    ) { Column(content = content) }
}

// the switch of the shared rows, for rows that lay themselves out
@Composable
internal fun SettingsToggle(checked: Boolean, enabled: Boolean = true, onCheckedChange: (Boolean) -> Unit) {
    if (com.aurora.music.ui.theme.isGlassTheme()) com.aurora.music.ui.components.glass.GlassToggle(checked, onCheckedChange, enabled = enabled)
    else if (com.aurora.music.ui.theme.isPaperTheme()) com.aurora.music.ui.theme.PaperSwitch(checked, onCheckedChange, enabled = enabled)
    else com.aurora.music.ui.theme.Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
}

package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import com.aurora.music.ui.theme.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.ServerType
import com.aurora.music.data.updates.GitHubRelease
import com.aurora.music.desktop.audio.outputApis
import com.aurora.music.desktop.platform.BuildInfo
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.desktop.ui.LocalDesktopContainer

private class Notice(val name: String, val licenseName: String, val detail: String, val source: String)

private val notices: List<Notice> get() = listOf(
    Notice("FFmpeg", "LGPL-3.0", appString(R.string.text_audio_decoding_copyright_the_ffmpeg_developers_lgpl_3_0_or_later_6338f2),
        "https://github.com/bytedeco/javacpp-presets/tree/master/ffmpeg"),
)

private fun resourceText(path: String): String? =
    Notice::class.java.classLoader.getResourceAsStream(path)?.bufferedReader()?.use { it.readText() }

@Composable
fun AboutSettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val container = LocalDesktopContainer.current
    val uriHandler = LocalUriHandler.current
    val session by container.settingsStore.session.collectAsStateWithLifecycle(initialValue = null)
    var openNotice by remember { mutableStateOf<Notice?>(null) }
    var showFontLicenses by remember { mutableStateOf(false) }
    openNotice?.let { notice ->
        AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = { openNotice = null }, title = { Text(notice.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Text(notice.detail, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { openNotice = null }) { Text(appString(R.string.text_close_bbfa77)) } },
            dismissButton = { TextButton(onClick = { runCatching { uriHandler.openUri(notice.source) } }) { Text(appString(R.string.text_source_6da13a)) } })
    }
    if (showFontLicenses) {
        val licenses = remember {
            listOf(
                "DM Sans" to "dmsans-OFL.txt",
                "Plus Jakarta Sans" to "plusjakartasans-OFL.txt",
                "Manrope" to "manrope-OFL.txt",
                "Archivo" to "archivo-OFL.txt",
                "Chivo Mono" to "chivomono-OFL.txt",
            ).map { (name, file) -> name to (resourceText("font_licenses/$file") ?: "SIL Open Font License 1.1") }
        }
        AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, 
            onDismissRequest = { showFontLicenses = false },
            title = { Text(appString(R.string.font_licenses_title), maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    licenses.forEach { (name, license) ->
                        Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(license, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFontLicenses = false }) { Text(appString(R.string.text_close_bbfa77)) }
            },
        )
    }

    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.text_about_aurora_b4ed8c), onBack)
        SettingsScroll(contentPadding) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(72.dp).paperClip(CircleShape)
                        .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.GraphicEq, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(36.dp)) }
                Spacer(Modifier.width(18.dp))
                Column {
                    Text(appString(R.string.text_aurora_eeee9b), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(appString(R.string.text_version_d2f210, (BuildInfo.VERSION_NAME)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(appString(when { HostPlatform.isWindows -> R.string.text_windows_java_2566af; HostPlatform.isMac -> R.string.text_macos_java_4c1e2a; else -> R.string.text_linux_java_b7923f }, Runtime.version().feature()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            AppUpdateCard(container.appUpdater)
            Spacer(Modifier.height(8.dp))
            SettingsGroup {
                SettingsNavRow(Icons.Filled.Public, appString(R.string.about_website), GitHubRelease.WEBSITE_URL.substringAfter("//")) { runCatching { uriHandler.openUri(GitHubRelease.WEBSITE_URL) } }
                SettingsRowDivider()
                SettingsNavRow(Icons.Filled.Forum, appString(R.string.about_discord), GitHubRelease.DISCORD_URL.substringAfter("//")) { runCatching { uriHandler.openUri(GitHubRelease.DISCORD_URL) } }
            }
            Spacer(Modifier.height(8.dp))
            SettingsGroup {
                val source = when (session?.type) {
                    ServerType.AUDIOBOOKSHELF -> "Audiobookshelf"
                    ServerType.JELLYFIN -> "Jellyfin"
                    ServerType.PLEX -> "Plex"
                    ServerType.SUBSONIC -> "Subsonic / OpenSubsonic"
                    ServerType.SPOTIFY -> "Spotify"
                    ServerType.YOUTUBE_MUSIC -> "YouTube Music"
                ServerType.SOUNDCLOUD -> "SoundCloud"
                    ServerType.APPLE_MUSIC -> "Apple Music"
                    ServerType.LOCAL -> appString(R.string.text_on_this_device_a7f962)
                    ServerType.EXTENSION -> appString(R.string.text_extension_659087)
                    null -> "—"
                }
                InfoRow(appString(R.string.text_music_source_cb3c75), source)
                if (session != null && session?.type != ServerType.LOCAL) {
                    SettingsRowDivider(20.dp)
                    InfoRow(appString(R.string.text_signed_in_as_a02107), session?.username ?: "—")
                }
                SettingsRowDivider(20.dp)
                InfoRow(appString(R.string.text_playback_engine_0255b8), "FFmpeg ${ffmpegVersion()} · ${outputApis()}")
                SettingsRowDivider(20.dp)
                InfoRow("Compose Multiplatform", BuildInfo.COMPOSE_VERSION)
            }
            Spacer(Modifier.height(8.dp))
            Column(Modifier.padding(horizontal = 8.dp)) {
                notices.forEach { notice ->
                    TextButton(onClick = { openNotice = notice }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) { Text("${notice.name} · ${notice.licenseName}") }
                }
                TextButton(onClick = { showFontLicenses = true }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) { Text(appString(R.string.font_licenses_title)) }
            }
            Text(
                appString(R.string.text_built_with_compose_multiplatform_material_3_389c3a),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = settingsSide(), vertical = 12.dp),
            )
        }
    }
}

private fun ffmpegVersion(): String =
    org.bytedeco.ffmpeg.global.avutil::class.java.`package`?.implementationVersion?.substringBefore('-') ?: ""

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, modifier = Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, modifier = Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

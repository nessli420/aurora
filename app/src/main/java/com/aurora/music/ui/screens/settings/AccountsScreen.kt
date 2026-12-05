package com.aurora.music.ui.screens.settings

import com.aurora.music.localization.localizedMediaType
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.localization.appString
import com.aurora.music.R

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import com.aurora.music.AuroraApplication
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SoundCloudSyncStatus
import com.aurora.music.data.accountKey

@Composable
fun AccountsScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onSwitch: (Session) -> Unit,
    onForget: (Session) -> Unit,
    onAddAccount: () -> Unit,
    onSignIn: (ServerType) -> Unit = {},
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val container = (ctx.applicationContext as AuroraApplication).container
    val saved by container.settingsStore.savedSessions.collectAsStateWithLifecycle(initialValue = emptyList())
    val active by container.settingsStore.session.collectAsStateWithLifecycle(initialValue = null)
    fun key(s: Session?) = s?.accountKey().orEmpty()
    val activeKey = key(active)
    val syncStatuses by container.soundCloudSyncStatuses.collectAsStateWithLifecycle()
    val offline by container.offline.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var verifying by remember { mutableStateOf<String?>(null) }

    // always offered so you can jump to local even without a saved login
    val localSession = remember { Session.local() }
    var pendingLocalKey by rememberSaveable { mutableStateOf<String?>(null) }
    val audioPerm = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE
    val permLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        val requestedKey = pendingLocalKey
        pendingLocalKey = null
        if (granted) scope.launch {
            val accounts = container.settingsStore.savedSessions.first()
            onSwitch(accounts.firstOrNull { it.type == ServerType.LOCAL && it.accountKey() == requestedKey } ?: Session.local(accounts))
        }
    }
    val switchLocal: (Session) -> Unit = { selected ->
        scope.launch {
            if (container.localLibrary.canReadLibrary()) onSwitch(selected) else {
                pendingLocalKey = selected.accountKey()
                permLauncher.launch(audioPerm)
            }
        }
    }

    val rows = remember(saved) { saved + (if (saved.none { it.type == ServerType.LOCAL }) listOf(localSession) else emptyList()) }

    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.text_accounts_36bae3), onBack)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            item { SettingsSectionTitle(appString(R.string.text_switch_account_a28b02)) }
            item {
                SettingsGroup {
                    rows.forEachIndexed { i, s ->
                        if (i > 0) SettingsRowDivider()
                        val isLocalRow = s.type == ServerType.LOCAL
                        val status = if (s.type == ServerType.SOUNDCLOUD && !s.isGuest) syncStatuses[s.userId] ?: SoundCloudSyncStatus.IDLE else null
                        AccountRow(
                            session = s,
                            syncLabel = status?.let {
                                appString(when (it) {
                                    SoundCloudSyncStatus.IDLE -> if (offline) R.string.text_offline_e01fa7 else R.string.text_connected_c2f9b7
                                    SoundCloudSyncStatus.QUEUED -> R.string.soundcloud_sync_queued
                                    SoundCloudSyncStatus.SYNCING -> R.string.soundcloud_sync_active
                                    SoundCloudSyncStatus.VERIFICATION_REQUIRED -> R.string.soundcloud_sync_check
                                    SoundCloudSyncStatus.SIGN_IN_REQUIRED -> R.string.soundcloud_sync_signin
                                })
                            },
                            isActive = key(s) == activeKey,
                            canForget = saved.any { key(it) == key(s) },   // only saved logins can be forgotten
                            onSignIn = if (s.isGuest || status == SoundCloudSyncStatus.SIGN_IN_REQUIRED) ({ onSignIn(s.type) }) else null,
                            onClick = {
                                if (key(s) == activeKey) Unit
                                else if (isLocalRow) switchLocal(s)
                                else onSwitch(s)
                            },
                            onForget = { onForget(s) },
                        )
                        if (status == SoundCloudSyncStatus.VERIFICATION_REQUIRED) {
                            SettingsNavRow(Icons.Filled.VerifiedUser, appString(R.string.soundcloud_verify),
                                appString(R.string.soundcloud_captcha_hint), value = if (verifying == key(s)) "…" else null) {
                                if (verifying == null) {
                                    verifying = key(s)
                                    scope.launch {
                                        try { container.verifySoundCloud(s) } finally { verifying = null }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
            item {
                SettingsGroup {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClick = onAddAccount).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp).padding(8.dp))
                        Spacer(Modifier.width(14.dp))
                        Text(appString(R.string.text_add_another_account_5dcc79), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            item {
                Text(
                    appString(R.string.text_switching_servers_stops_playback_from_the_previous_one_cbfa45),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun AccountRow(session: Session, syncLabel: String?, isActive: Boolean, canForget: Boolean, onClick: () -> Unit, onForget: () -> Unit, onSignIn: (() -> Unit)? = null) {
    val badge = when (session.type) {
        ServerType.SPOTIFY -> "S"
        ServerType.YOUTUBE_MUSIC -> "Y"
        ServerType.SOUNDCLOUD -> "SC"
        ServerType.APPLE_MUSIC -> "AM"
        ServerType.AUDIOBOOKSHELF -> "ABS"
        ServerType.JELLYFIN -> "J"
        ServerType.PLEX -> "P"
        ServerType.LOCAL -> "L"
        ServerType.SUBSONIC -> "N"
        ServerType.EXTENSION -> "E"
    }
    val host = session.server.removePrefix("http://").removePrefix("https://")
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).paperClip(CircleShape)
                .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))),
            contentAlignment = Alignment.Center,
        ) { Text(badge, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onPrimary) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(if (session.type == ServerType.LOCAL) appString(R.string.text_local_library_a4b3e0) else session.username, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = syncLabel ?: host.takeUnless { session.type == ServerType.LOCAL }
            Text(listOfNotNull(session.typeLabel.localizedMediaType(), detail).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // a guest can still sign in later; the account takes the guest's place and its likes come along
        if (onSignIn != null) TextButton(onClick = onSignIn) { Text(appString(R.string.guest_sign_in), fontWeight = FontWeight.Bold) }
        if (isActive) {
            Row(
                Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(appString(R.string.text_active_a733b8), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
        } else if (canForget) {
            Icon(
                Icons.Filled.Delete, appString(R.string.text_forget_03d5d8),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onForget).padding(9.dp),
            )
        }
    }
}

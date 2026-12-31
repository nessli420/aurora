package com.aurora.music.ui.screens.auth

import com.aurora.music.ui.theme.block
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.localization.appString

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.text.style.TextOverflow
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.pressClickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.OutlinedButton
import com.aurora.music.ui.theme.Button
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Album
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.aurora.music.ui.theme.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.AuroraApplication
import kotlinx.coroutines.launch
import com.aurora.music.data.ServerType
import com.aurora.music.ui.components.launchOrTell
import com.aurora.music.data.ThemeStyle
import com.aurora.music.ui.theme.AuroraRose
import com.aurora.music.ui.theme.auroraBackdrop
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.theme.styleColorScheme
import com.aurora.music.viewmodel.AuthStep
import com.aurora.music.viewmodel.AuthUiState

@Composable
fun SignInScreen(
    state: AuthUiState,
    onSelectType: (ServerType) -> Unit,
    onScheme: (String) -> Unit,
    onHost: (String) -> Unit,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onBack: () -> Unit,
    canContinueServer: Boolean,
    onContinueServer: () -> Unit,
    canSubmit: Boolean,
    onSignIn: () -> Unit,
    onAuthUrlOpened: () -> Unit = {},
    onLocal: () -> Unit = {},
    onConnectSpotify: (String) -> Unit = {},
    onConnectSpotifyWeb: (String, com.aurora.music.data.SpotifyWebProfile?) -> Unit = { _, _ -> },
    onConnectYouTubeMusic: (String) -> Unit = {},
    onConnectSoundCloud: (String) -> Unit = {},
    onConnectAppleMusic: (String) -> Unit = {},
    onContinueAsGuest: () -> Unit = {},
    savedSessions: List<com.aurora.music.data.Session> = emptyList(),
    onUseSaved: (com.aurora.music.data.Session) -> Unit = {},
    onQuickConnect: () -> Unit = {},
    onCancelQuickConnect: () -> Unit = {},
) {
    val ctx = LocalContext.current
    LaunchedEffect(state.pendingAuthUrl) {
        val url = state.pendingAuthUrl ?: return@LaunchedEffect
        runCatching {
            ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        }
        onAuthUrlOpened()
    }
    val container = (ctx.applicationContext as AuroraApplication).container
    val scope = rememberCoroutineScope()
    val audioPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    var permDenied by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var folderFailed by remember { mutableStateOf(false) }
    val pickMusicFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scope.launch {
            try {
                container.addMusicFolder(tree)
                onLocal()
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                folderFailed = true
            }
        }
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { permDenied = false; onLocal() } else permDenied = true
    }
    val requestLocal: () -> Unit = {
        scope.launch {
            if (container.localLibrary.canReadLibrary()) onLocal() else permLauncher.launch(audioPerm)
        }
    }
    BackHandler(enabled = state.step != AuthStep.TYPE) { if (!state.loading) onBack() }
    val scroll = rememberScrollState()
    LaunchedEffect(state.step) { scroll.scrollTo(0) }
    val lights = isLightsTheme()
    // this page is dark in every theme
    val palette = if (lights) styleColorScheme(ThemeStyle.LIGHTS, dark = true) else darkColorScheme(primary = AuroraRose, onPrimary = Color(0xFF281019),
        background = Color(0xFF111216), surface = Color(0xFF1B1D23), surfaceContainerHigh = Color(0xFF24262D),
        onBackground = Color(0xFFF6F2F3), onSurface = Color(0xFFF6F2F3), onSurfaceVariant = Color(0xFFB5B0BA),
        outline = Color(0xFF45434C), outlineVariant = Color(0xFF303139))
    MaterialTheme(colorScheme = palette) {
        Box(if (lights) Modifier.fillMaxSize().auroraBackdrop() else Modifier.fillMaxSize().background(palette.background)) {
            if (!lights) Box(Modifier.fillMaxWidth().height(280.dp).background(Brush.verticalGradient(listOf(AuroraRose.copy(alpha = .09f), Color.Transparent))))
            Column(Modifier.align(Alignment.TopCenter).widthIn(max = 640.dp).fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).imePadding()
                .verticalScroll(scroll).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.step != AuthStep.TYPE) {
                        IconButton(onClick = onBack, enabled = !state.loading) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36)) }
                    } else {
                        Icon(painterResource(R.drawable.ic_aurora_logo), null, Modifier.size(32.dp), tint = AuroraRose)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(appString(R.string.text_aurora_eeee9b), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    Text(if (state.step == AuthStep.TYPE) appString(R.string.text_your_music_your_way_db5743) else when (state.step) {
                        AuthStep.SERVER -> appString(R.string.text_01_address_ea85bc)
                        AuthStep.CREDENTIALS -> appString(R.string.text_02_account_8088a4)
                        else -> appString(R.string.text_connect_6e2889)
                    }, style = MaterialTheme.typography.labelSmall, color = palette.onSurfaceVariant, letterSpacing = 1.sp)
                }
                AnimatedContent(state.step, transitionSpec = {
                    val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (fadeIn(Motion.enter()) + slideInHorizontally(Motion.enter()) { dir * it / 10 }) togetherWith
                        (fadeOut(Motion.exit()) + slideOutHorizontally(Motion.exit()) { -dir * it / 10 }) using SizeTransform(clip = false)
                }, label = "authStep") { step ->
                Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(when (step) {
                        AuthStep.TYPE -> appString(R.string.text_a_home_for_your_music_20a46f)
                        AuthStep.SERVER -> appString(R.string.text_connect_your_server_8989fc)
                        AuthStep.CREDENTIALS -> appString(when (state.type) {
                            ServerType.AUDIOBOOKSHELF -> R.string.audiobookshelf_connect
                            ServerType.PLEX -> R.string.plex_connect_title
                            else -> R.string.text_make_yourself_at_home_3ea2e2
                        })
                        AuthStep.SPOTIFY -> appString(R.string.text_connect_spotify_529d56)
                        AuthStep.YOUTUBE_MUSIC -> appString(R.string.text_connect_youtube_music_64e032)
                        AuthStep.SOUNDCLOUD -> appString(R.string.soundcloud_connect_title)
                        AuthStep.APPLE_MUSIC -> appString(R.string.apple_music_connect_title)
                    }, fontSize = if (step == AuthStep.TYPE) 38.sp else 30.sp, lineHeight = if (step == AuthStep.TYPE) 43.sp else 36.sp, fontWeight = FontWeight.Bold, color = palette.onBackground)
                    Text(when (step) {
                        AuthStep.TYPE -> appString(R.string.text_your_collection_and_your_discoveries_together_in_one_player_093361)
                        AuthStep.SERVER -> appString(R.string.text_enter_the_address_of_your_server_3f01ed, when (state.type) {
                            ServerType.AUDIOBOOKSHELF -> "Audiobookshelf"
                            ServerType.JELLYFIN -> "Jellyfin"
                            ServerType.PLEX -> "Plex"
                            else -> appString(R.string.text_navidrome_or_subsonic_4e1c18)
                        })
                        AuthStep.CREDENTIALS -> appString(when (state.type) {
                            ServerType.AUDIOBOOKSHELF -> R.string.audiobookshelf_key_hint
                            ServerType.PLEX -> R.string.plex_token_detail
                            else -> R.string.text_use_your_server_account_to_open_your_library_800ff2
                        })
                        AuthStep.SPOTIFY -> appString(R.string.text_bring_your_playlists_and_saved_music_into_aurora_df697e)
                        AuthStep.YOUTUBE_MUSIC -> appString(R.string.text_your_favourites_mixes_and_new_discoveries_6c2fa1)
                        AuthStep.SOUNDCLOUD -> appString(R.string.soundcloud_connect_subtitle)
                        AuthStep.APPLE_MUSIC -> appString(R.string.apple_music_connect_subtitle)
                    }, style = MaterialTheme.typography.bodyLarge, color = palette.onSurfaceVariant)
                }
                when (step) {
                    AuthStep.TYPE -> TypeStep(onSelectType, requestLocal, permDenied, { pickMusicFolder.launchOrTell(ctx, null) }, folderFailed,
                        savedSessions, onUseSaved, !state.loading)
                    AuthStep.SERVER -> ServerStep(state, onScheme, onHost, canContinueServer, onContinueServer)
                    AuthStep.CREDENTIALS -> CredentialsStep(state, onUsername, onPassword, onBack, canSubmit, onSignIn, onQuickConnect, onCancelQuickConnect)
                    AuthStep.SPOTIFY -> SpotifyWebStep(state, onConnectSpotifyWeb) { SpotifyStep(state, onConnectSpotify) }
                    AuthStep.YOUTUBE_MUSIC -> YouTubeMusicStep(state, onConnectYouTubeMusic, onContinueAsGuest)
                    AuthStep.SOUNDCLOUD -> SoundCloudStep(state, onConnectSoundCloud, onContinueAsGuest)
                    AuthStep.APPLE_MUSIC -> AppleMusicStep(state, onConnectAppleMusic, onContinueAsGuest)
                }
                }
                }
                AnimatedVisibility(state.loading && state.quickConnectCode == null, enter = fadeIn(Motion.enter()) + expandVertically(Motion.enter()),
                    exit = fadeOut(Motion.exit()) + shrinkVertically(Motion.exit())) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = AuroraRose, strokeWidth = 2.dp)
                    Text(appString(R.string.text_connecting_your_library_a0430a), color = palette.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                }
                AnimatedVisibility(state.error != null) {
                    Surface(color = palette.errorContainer, shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(16.dp))) {
                        Text(state.error.orEmpty(), Modifier.fillMaxWidth().padding(16.dp), color = palette.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun TypeStep(onSelectType: (ServerType) -> Unit, onLocal: () -> Unit, permDenied: Boolean, onPickFolder: () -> Unit, folderFailed: Boolean,
    savedSessions: List<com.aurora.music.data.Session>, onUseSaved: (com.aurora.music.data.Session) -> Unit, enabled: Boolean) {
    var savedExpanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (savedSessions.isNotEmpty()) {
            TextButton(onClick = { savedExpanded = !savedExpanded }, modifier = Modifier.fillMaxWidth()) {
                Text(if (savedExpanded) appString(R.string.text_hide_saved_accounts_d0e9da) else appString(R.string.text_continue_with_a_saved_account_a6bc3a, (savedSessions.size)))
            }
            AnimatedVisibility(savedExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    savedSessions.forEach { account ->
                        ServerTypeCard(Icons.Outlined.Person, account.username.ifBlank { account.typeLabel.localizedMediaType() }, account.typeLabel.localizedMediaType(), enabled = enabled) { onUseSaved(account) }
                    }
                }
            }
        }
        ServerTypeCard(Icons.Outlined.PhoneAndroid, appString(R.string.text_music_on_this_device_21b6e9), appString(R.string.text_start_listening_without_an_account_2e734d), enabled = enabled, featured = true, onClick = onLocal)
        SourceLabel(appString(R.string.text_streaming_0247ce))
        ServerTypeCard(Icons.Outlined.PlayCircle, "YouTube Music", appString(R.string.text_your_google_account_playlists_and_mixes_120c0f), enabled = enabled) { onSelectType(ServerType.YOUTUBE_MUSIC) }
        ServerTypeCard(Icons.Outlined.MusicNote, "Spotify", appString(R.string.text_your_library_played_through_youtube_a53b5e), enabled = enabled) { onSelectType(ServerType.SPOTIFY) }
        ServerTypeCard(Icons.Outlined.GraphicEq, "SoundCloud", appString(R.string.soundcloud_card_detail), enabled = enabled) { onSelectType(ServerType.SOUNDCLOUD) }
        ServerTypeCard(Icons.Outlined.Album, "Apple Music", appString(R.string.apple_music_card_detail), enabled = enabled) { onSelectType(ServerType.APPLE_MUSIC) }
        SourceLabel(appString(R.string.text_your_server_d2f076))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ServerTile("Navidrome", appString(R.string.text_subsonic_compatible_b4584c), Icons.Outlined.Dns, Modifier.weight(1f), enabled) { onSelectType(ServerType.SUBSONIC) }
            ServerTile("Jellyfin", appString(R.string.text_your_media_library_77d854), Icons.Outlined.Cloud, Modifier.weight(1f), enabled) { onSelectType(ServerType.JELLYFIN) }
        }
        ServerTypeCard(Icons.AutoMirrored.Outlined.LibraryBooks, "Audiobookshelf", appString(R.string.audiobookshelf_description), enabled = enabled) { onSelectType(ServerType.AUDIOBOOKSHELF) }
        ServerTypeCard(Icons.Outlined.PlayCircle, "Plex", appString(R.string.setup_source_plex_detail), enabled = enabled) { onSelectType(ServerType.PLEX) }
        Text(appString(R.string.text_you_can_combine_local_files_server_libraries_and_youtube_music_la_8c6471), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        if (permDenied) {
            Text(appString(if (folderFailed) R.string.cue_folder_failed else R.string.local_folders_chosen_summary),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onPickFolder) { Text(appString(R.string.local_folders_add)) }
        }
    }
}

@Composable
private fun SourceLabel(label: String) {
    Text(label, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
}

@Composable
private fun ServerTile(title: String, subtitle: String, icon: ImageVector, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Column(modifier.block(RoundedCornerShape(20.dp), MaterialTheme.colorScheme.surface, edge = 0.dp, horizontal = 16.dp, vertical = 16.dp, press = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(20.dp)))
        .pressClickable(enabled = enabled, role = Role.Button, onClick = onClick)), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, tint = AuroraRose, modifier = Modifier.size(24.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SpotifyStep(state: AuthUiState, onConnect: (String) -> Unit) {
    val ctx = LocalContext.current
    var clientId by rememberSaveable { mutableStateOf("") }
    var setupExpanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Text(
            appString(R.string.text_aurora_streams_your_spotify_library_through_youtube_so_it_needs_y_23d0ad),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { setupExpanded = !setupExpanded }) { Text(if (setupExpanded) appString(R.string.text_hide_setup_instructions_9a08e8) else appString(R.string.text_set_up_your_spotify_app_de4e3c)) }
        AnimatedVisibility(setupExpanded) { Column {
        listOf(
            appString(R.string.text_open_the_spotify_developer_dashboard_and_create_an_app_20577c),
            appString(R.string.text_set_the_redirect_uri_to_exactly_aurora_spotify_407b7c),
            appString(R.string.text_under_apis_tick_web_api_and_android_61207d),
            appString(R.string.text_in_user_management_add_your_own_spotify_account_email_2a3bd3),
            appString(R.string.text_copy_the_app_s_client_id_and_paste_it_below_d4d070),
        ).forEachIndexed { i, line ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text("${i + 1}.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = AuroraRose, modifier = Modifier.width(22.dp))
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        } }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier.fillMaxWidth().paperClip(RoundedCornerShape(12.dp))
                .border(1.dp, AuroraRose.copy(alpha = 0.6f), com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(12.dp)))
                .clickable {
                    runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://developer.spotify.com/dashboard"))) }
                }
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Text(appString(R.string.text_open_spotify_dashboard_7a23e4), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = AuroraRose) }
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = clientId,
            onValueChange = { clientId = it.trim() },
            enabled = !state.loading,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (clientId.isNotBlank() && !state.loading) onConnect(clientId) }),
            modifier = Modifier.fillMaxWidth(),
            label = { Text(appString(R.string.text_client_id_a766cd)) },
            placeholder = { Text(appString(R.string.text_e_g_4e041c00d85a40d9_b863af)) },
            singleLine = true,
            shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(14.dp)),
            leadingIcon = { Icon(Icons.Outlined.MusicNote, null) },
            colors = fieldColors(),
        )
        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton(if (state.loading) "" else appString(R.string.text_connect_b65463), enabled = clientId.isNotBlank() && !state.loading, modifier = Modifier.weight(1f), loading = state.loading) { onConnect(clientId) }
        }
    }
}

@Composable
private fun ServerTypeCard(icon: ImageVector, title: String, subtitle: String, enabled: Boolean = true, featured: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().block(RoundedCornerShape(20.dp), if (featured) AuroraRose.copy(alpha = .10f) else MaterialTheme.colorScheme.surface, edge = 0.dp, horizontal = 16.dp, vertical = 16.dp, press = Modifier.border(1.dp, if (featured) AuroraRose.copy(alpha = .3f) else MaterialTheme.colorScheme.outlineVariant, com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(20.dp)))
        .pressClickable(enabled = enabled, role = Role.Button, onClick = onClick)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).paperClip(RoundedCornerShape(13.dp)).background(AuroraRose.copy(alpha = .10f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = AuroraRose, modifier = Modifier.size(23.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AuroraRose,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    focusedLeadingIconColor = AuroraRose,
    cursorColor = AuroraRose,
    focusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
    unfocusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.35f),
)

@Composable
private fun ServerStep(
    state: AuthUiState,
    onScheme: (String) -> Unit,
    onHost: (String) -> Unit,
    canContinue: Boolean,
    onContinue: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SchemePill("http://", state.scheme == "http://", Modifier.weight(1f)) { onScheme("http://") }
            SchemePill("https://", state.scheme == "https://", Modifier.weight(1f)) { onScheme("https://") }
        }
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = state.host,
            onValueChange = onHost,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(appString(R.string.text_server_address_b06792)) },
            placeholder = { Text(when (state.type) {
                ServerType.JELLYFIN -> "192.168.1.10:8096"
                ServerType.AUDIOBOOKSHELF -> "192.168.1.10:13378"
                ServerType.PLEX -> "192.168.1.10:32400"
                else -> "192.168.1.10:4533"
            }) },
            singleLine = true,
            shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(14.dp)),
            leadingIcon = { Icon(Icons.Outlined.Dns, null) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { if (canContinue) onContinue() }),
            colors = fieldColors(),
        )
        if (state.type == ServerType.PLEX) {
            Text(appString(R.string.plex_server_detail), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton(appString(R.string.text_continue_2e0262), enabled = canContinue, modifier = Modifier.weight(1f), onClick = onContinue)
        }
    }
}

@Composable
private fun CredentialsStep(
    state: AuthUiState,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onBack: () -> Unit,
    canSubmit: Boolean,
    onSignIn: () -> Unit,
    onQuickConnect: () -> Unit,
    onCancelQuickConnect: () -> Unit,
) {
    var passwordVisible by remember(state.type) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val isPlex = state.type == ServerType.PLEX
    Column(Modifier.fillMaxWidth()) {
        Surface(color = MaterialTheme.colorScheme.surface, shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(16.dp))) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Dns, null, tint = AuroraRose)
                Spacer(Modifier.width(12.dp))
                Text(state.scheme + state.host, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = onBack, enabled = !state.loading) { Text(appString(R.string.text_edit_530164)) }
            }
        }
        Spacer(Modifier.height(20.dp))
        if (state.quickConnectCode != null) {
            QuickConnectPanel(state, onCancelQuickConnect)
            return@Column
        }
        if (!state.type.usesApiKeyForm) {
            OutlinedTextField(
                value = state.username,
                onValueChange = onUsername,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(appString(R.string.text_username_84c290)) },
                singleLine = true,
                shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(14.dp)),
                leadingIcon = { Icon(Icons.Outlined.Person, null) },
                enabled = !state.loading,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
                colors = fieldColors(),
            )
            Spacer(Modifier.height(14.dp))
        }
        OutlinedTextField(
            value = state.password,
            onValueChange = onPassword,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(appString(when (state.type) {
                ServerType.AUDIOBOOKSHELF -> R.string.text_api_key_cf678c
                ServerType.PLEX -> R.string.plex_token_label
                else -> R.string.text_password_8be3c9
            })) },
            singleLine = true,
            shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(14.dp)),
            leadingIcon = { Icon(Icons.Outlined.Lock, null) },
            enabled = !state.loading,
            trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    Icon(if (passwordVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        appString(when {
                            state.type == ServerType.AUDIOBOOKSHELF && passwordVisible -> R.string.audiobookshelf_hide_key
                            state.type == ServerType.AUDIOBOOKSHELF -> R.string.audiobookshelf_show_key
                            isPlex && passwordVisible -> R.string.plex_token_hide
                            isPlex -> R.string.plex_token_show
                            passwordVisible -> R.string.text_hide_password_e40123
                            else -> R.string.text_show_password_044b85
                        }))
                }
            },
            visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (canSubmit && !state.loading) { focus.clearFocus(); onSignIn() } }),
            colors = fieldColors(),
        )
        if (isPlex) {
            TextButton(onClick = {
                runCatching {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://support.plex.tv/articles/204059436-finding-an-authentication-token-x-plex-token/")))
                }
            }) { Text(appString(R.string.plex_token_help)) }
        }
        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton(if (state.loading) "" else appString(R.string.text_connect_b65463), enabled = canSubmit && !state.loading, modifier = Modifier.weight(1f), loading = state.loading, onClick = onSignIn)
        }
        if (state.type.supportsQuickConnect) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { focus.clearFocus(); onQuickConnect() }, enabled = !state.loading,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(16.dp))) {
                Text(appString(R.string.jellyfin_quick_connect), style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(8.dp))
            Text(appString(R.string.jellyfin_quick_connect_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun QuickConnectPanel(state: AuthUiState, onCancel: () -> Unit) {
    val context = LocalContext.current
    val code = state.quickConnectCode.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(color = MaterialTheme.colorScheme.surface, shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(16.dp))) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(appString(R.string.jellyfin_quick_connect_code), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(code, fontSize = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp, color = AuroraRose)
                }
            }
        }
        Text(appString(R.string.jellyfin_quick_connect_steps), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = AuroraRose, strokeWidth = 2.dp)
            Text(appString(R.string.jellyfin_quick_connect_waiting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = {
                val url = com.aurora.music.data.remote.JellyfinClient.normalizeServer(state.scheme + state.host) + "/web/#/quickconnect?code=$code"
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            }, modifier = Modifier.weight(1f).heightIn(min = 54.dp), shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(16.dp))) {
                Text(appString(R.string.jellyfin_quick_connect_open), style = MaterialTheme.typography.titleSmall)
            }
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 54.dp)) { Text(appString(R.string.text_cancel_77dfd2)) }
        }
    }
}

@Composable
private fun SchemePill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val fill by animateColorAsState(if (selected) AuroraRose else MaterialTheme.colorScheme.surface.copy(alpha = 0.4f), Motion.state(), label = "schemeFill")
    val ink by animateColorAsState(if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "schemeInk")
    Box(
        modifier
            .height(46.dp)
            .paperClip(RoundedCornerShape(12.dp))
            .background(fill)
            .then(if (selected) Modifier else Modifier.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(12.dp))))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = ink,
        )
    }
}

@Composable
private fun PrimaryButton(label: String, enabled: Boolean, modifier: Modifier = Modifier, loading: Boolean = false, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 54.dp), shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(16.dp))) {
        AnimatedContent(loading, transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) }, contentAlignment = Alignment.Center, label = "primaryButton") { busy ->
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun GuestOption(enabled: Boolean, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onClick, enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(16.dp))) {
            Text(appString(R.string.guest_continue), style = MaterialTheme.typography.titleSmall)
        }
        Text(appString(R.string.guest_detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

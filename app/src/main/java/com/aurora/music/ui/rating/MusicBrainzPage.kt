package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Looks3
import androidx.compose.material.icons.filled.Looks4
import androidx.compose.material.icons.filled.Looks5
import androidx.compose.material.icons.filled.LooksOne
import androidx.compose.material.icons.filled.LooksTwo
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.RatingCenter
import com.aurora.music.data.RatingKind
import com.aurora.music.data.Ratings
import com.aurora.music.data.remote.MetaBrainzAuth
import com.aurora.music.data.settings.IntegrationSettings
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.explore.bigText
import com.aurora.music.ui.screens.settings.RowScaffold
import com.aurora.music.ui.screens.settings.SettingsCell
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsNavRow
import com.aurora.music.ui.screens.settings.SettingsReveal
import com.aurora.music.ui.screens.settings.SettingsRowDivider
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.screens.settings.SettingsSwitchRow
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.isClassicLook
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder

private const val MUSICBRAINZ_APPLICATIONS = "https://metabrainz.org/profile/applications"
private const val HOMEPAGE = "https://auroraplayer.lol"

// an address keeps its order inside arabic and urdu, where its last slash would move to the front
private fun shown(address: String) = "\u2066$address\u2069"

// as the form on metabrainz.org names them
private const val HOMEPAGE_FIELD = "Homepage"
private const val REDIRECT_FIELD = "Redirect URIs"

// [user] is null while signed out and "" when the name couldn't be read
private class Connected(val user: String?, val send: Boolean, val average: Boolean, val saved: Ratings.Saved, val waiting: Int)

// what the page of both apps shows; [keys] is the id and secret of the last sign-in, [under] is how much of the page its bar covers, [onOpen] shows an address in the browser
@Composable
internal fun MusicBrainzPage(connect: MusicBrainzConnect, keys: Pair<String, String>, ratings: RatingCenter, settings: IntegrationSettings, under: Dp, onOpen: (String) -> Unit) {
    val login = connect.login
    // null until all of it has been read, or a switch would turn itself off in front of somebody
    val read by remember(login, ratings, settings) {
        combine(login.name, settings.musicBrainzSend, settings.musicBrainzAverage, ratings.saved.saved, ratings.waitingStars, ::Connected)
    }.collectAsState(null)
    val refused = refused(login, ratings)
    val now = read ?: return
    val user = now.user
    Column(Modifier.fillMaxWidth()) {
        if (user == null) Steps(onOpen) else Account(user, now, refused, settings)
        if (user == null || refused) SignIn(connect, keys, again = user != null, under, onOpen)
        // the address of the ratings needs the name, and nothing is rated without one
        if (!user.isNullOrEmpty()) YourRatings(user, now, refused, onOpen)
        if (user != null) Disconnect(login)
        Note(appString(R.string.musicbrainz_public))
    }
}

// musicbrainz.org can also turn away a login that metabrainz.org still renews
@Composable
private fun refused(login: MusicBrainzLogin, ratings: RatingCenter): Boolean =
    login.refused.collectAsState().value || ratings.accounts.collectAsState().value.musicBrainzRefused

@Composable
private fun Steps(onOpen: (String) -> Unit) {
    SettingsSectionTitle(appString(R.string.musicbrainz_get_key))
    Note(appString(R.string.musicbrainz_why))
    SettingsGroup {
        RowScaffold(Icons.Filled.LooksOne, appString(R.string.musicbrainz_create), appString(R.string.musicbrainz_create_summary), { onOpen("$MUSICBRAINZ_APPLICATIONS/create") }) {
            Trailing(Icons.AutoMirrored.Filled.OpenInNew)
        }
        SettingsRowDivider()
        RowScaffold(Icons.Filled.LooksTwo, appString(R.string.musicbrainz_fill_in), appString(R.string.musicbrainz_fill_in_summary, "Application Name", "Description"), null) {}
        SettingsRowDivider()
        CopyRow(Icons.Filled.Looks3, HOMEPAGE_FIELD, HOMEPAGE)
        SettingsRowDivider()
        CopyRow(Icons.Filled.Looks4, REDIRECT_FIELD, MetaBrainzAuth.CALLBACK)
    }
}

@Composable
private fun CopyRow(icon: ImageVector, field: String, address: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(0) }
    LaunchedEffect(copied) { if (copied > 0) { delay(2_000); copied = 0 } }
    RowScaffold(icon, appString(R.string.musicbrainz_redirect, field), shown(address), {
        clipboard.setText(AnnotatedString(address))
        copied++
    }) { if (copied > 0) Trailing(Icons.Filled.Check, appString(R.string.song_link_copied, field)) else Trailing(Icons.Filled.ContentCopy) }
}

@Composable
private fun Account(user: String, now: Connected, refused: Boolean, settings: IntegrationSettings) {
    val scope = rememberCoroutineScope()
    SettingsSectionTitle(appString(R.string.text_account_85dfa3))
    SettingsGroup {
        val status = when {
            !now.send -> appString(R.string.musicbrainz_send_off)
            refused -> user.ifEmpty { null }
            user.isEmpty() -> appString(R.string.text_connected_c2f9b7)
            else -> appString(R.string.text_connected_as_fc3300, user)
        }
        SettingsSwitchRow(Icons.Filled.Star, appString(R.string.musicbrainz_send), status, now.send) { scope.launch { settings.setMusicBrainzSend(it) } }
        if (refused) Problem(appString(R.string.musicbrainz_refused))
        SettingsRowDivider()
        SettingsSwitchRow(Icons.Filled.Group, appString(R.string.musicbrainz_average), appString(R.string.musicbrainz_average_summary), now.average) { scope.launch { settings.setMusicBrainzAverage(it) } }
    }
}

@Composable
private fun YourRatings(user: String, now: Connected, refused: Boolean, onOpen: (String) -> Unit) {
    val (songs, albums) = remember(now.saved) { now.saved.rated() }
    val counts = joined(if (songs > 0) appPlural(R.plurals.track_count, songs) else null, if (albums > 0) appPlural(R.plurals.album_count, albums) else null)
    SettingsSectionTitle(appString(R.string.musicbrainz_ratings))
    SettingsGroup {
        RowScaffold(Icons.Filled.LibraryMusic, appString(R.string.musicbrainz_your_ratings), counts.ifEmpty { appString(R.string.musicbrainz_your_ratings_summary) },
            { onOpen("https://musicbrainz.org/user/${URLEncoder.encode(user, "UTF-8").replace("+", "%20")}/ratings") }) {
            Trailing(Icons.AutoMirrored.Filled.OpenInNew)
        }
        // the last number stays up while the row folds away
        val last = remember { intArrayOf(0) }
        if (now.waiting > 0) last[0] = now.waiting
        val waiting = last[0]
        // most ratings go out within seconds, and a row that says 0 tells nothing
        SettingsReveal(now.waiting > 0) {
            SettingsRowDivider()
            Box(Modifier.semantics(mergeDescendants = true) {}) {
                RowScaffold(Icons.Filled.Schedule, appString(R.string.musicbrainz_waiting_to_send), if (now.send && !refused) appString(R.string.musicbrainz_waiting_to_send_summary) else null, null) {
                    Text(String.format(AppStrings.locale, "%d", waiting), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// songs and albums; one that was found under several names counts once
internal fun Ratings.Saved.rated(): Pair<Int, Int> =
    matched.values.flatten().map { it.target }.distinctBy { it.mbid }.filter { (stars[it.mbid] ?: 0) > 0 }.partition { it.kind == RatingKind.SONG }.let { (songs, albums) -> songs.size to albums.size }

// what the list of integrations says next to its name
@Composable
internal fun musicBrainzStatus(connect: MusicBrainzConnect, ratings: RatingCenter, settings: IntegrationSettings): String {
    val name by connect.login.name.collectAsState(null)
    val refused = refused(connect.login, ratings)
    val send by settings.musicBrainzSend.collectAsState(true)
    val user = name
    return when {
        connect.last?.waiting == true -> appString(R.string.text_connecting_fd3e79)
        user == null -> appString(R.string.text_not_connected_8b02f3)
        refused -> appString(R.string.musicbrainz_sign_in_again)
        !send -> appString(R.string.text_paused_c7dfb6)
        else -> user.ifEmpty { appString(R.string.text_connected_c2f9b7) }
    }
}

@Composable
private fun SignIn(connect: MusicBrainzConnect, keys: Pair<String, String>, again: Boolean, under: Dp, onOpen: (String) -> Unit) {
    val last = connect.last
    val saved = last?.let { it.id to it.secret } ?: keys
    var id by rememberSaveable { mutableStateOf<String?>(null) }
    var secret by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val clientId = id ?: saved.first
    // android brings back a typed id but not its secret, and the saved one belongs to another id
    val clientSecret = secret ?: if (clientId.trim() == saved.first) saved.second else ""

    fun start() {
        problem = when {
            clientId.isBlank() || clientSecret.isBlank() -> appString(R.string.musicbrainz_keys_missing)
            // all that metabrainz.org shows until its eye is pressed
            clientSecret.trim().all { it == '*' } -> appString(R.string.musicbrainz_secret_hidden)
            else -> null
        }
        if (problem == null) connect.start(clientId.trim(), clientSecret.trim(), onOpen)
    }

    SettingsSectionTitle(appString(R.string.text_connect_b65463))
    SettingsGroup {
        if (last?.waiting == true) {
            RowScaffold(Icons.Filled.Language, appString(R.string.musicbrainz_waiting), appString(R.string.text_allow_access_in_the_browser_then_return_here_4c48b2), null) {
                CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp), strokeWidth = 2.dp)
            }
            last.page?.let { address ->
                SettingsRowDivider()
                RowScaffold(Icons.AutoMirrored.Filled.OpenInNew, appString(R.string.musicbrainz_open_again), appString(R.string.musicbrainz_open_again_summary), { onOpen(address) }) {}
            }
            SettingsRowDivider()
            RowScaffold(Icons.Filled.Close, appString(R.string.text_cancel_77dfd2), null, connect::cancel) {}
        } else {
            RowScaffold(if (again) Icons.Filled.Language else Icons.Filled.Looks5, appString(R.string.musicbrainz_copy_keys), appString(R.string.musicbrainz_copy_keys_summary),
                { onOpen(MUSICBRAINZ_APPLICATIONS) }) { Trailing(Icons.AutoMirrored.Filled.OpenInNew) }
            OutlinedTextField(clientId, { id = it; problem = null }, label = { Text(appString(R.string.text_client_id_a766cd)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), modifier = fieldModifier())
            OutlinedTextField(clientSecret, { secret = it; problem = null }, label = { Text(appString(R.string.musicbrainz_client_secret)) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { start() }), modifier = fieldModifier())
            // what came of the last try stands until its keys are changed
            val said = problem ?: last?.takeIf { it.id == clientId.trim() && it.secret == clientSecret.trim() }?.outcome?.problem()
            val view = remember { BringIntoViewRequester() }
            var tall by remember { mutableIntStateOf(0) }
            val covered = with(LocalDensity.current) { under.toPx() }
            // it would push the row below it behind the bar; a frame later both have their place, but behind the browser android gives them none
            LaunchedEffect(said, tall > 0) { if (said != null && tall > 0) { withFrameNanos {}; view.bringIntoView(Rect(0f, 0f, 1f, tall + covered)) } }
            Column(Modifier.bringIntoViewRequester(view).onPlaced { tall = it.size.height }) {
                if (said != null) Problem(said)
                SettingsNavRow(Icons.Filled.Star, if (!again) appString(R.string.musicbrainz_connect) else appString(R.string.musicbrainz_sign_in_again),
                    appString(R.string.musicbrainz_connect_summary), if (again || bigText()) null else appString(R.string.text_connect_b65463), onClick = ::start)
            }
        }
    }
    if (last?.waiting == true) Note(appString(R.string.musicbrainz_waiting_note, REDIRECT_FIELD, shown(MetaBrainzAuth.CALLBACK)))
}

@Composable
private fun Disconnect(login: MusicBrainzLogin) {
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    SettingsSectionTitle(appString(R.string.musicbrainz_connection))
    SettingsGroup {
        SettingsNavRow(Icons.Filled.LinkOff, appString(R.string.musicbrainz_disconnect), appString(R.string.musicbrainz_disconnect_summary), if (leaving) "…" else null) {
            if (leaving) return@SettingsNavRow
            leaving = true
            // leaving the page must not stop it halfway
            scope.launch { withContext(NonCancellable) { login.signOut() }; leaving = false }
        }
    }
}

private fun MusicBrainzSignIn.problem(): String? = when (this) {
    MusicBrainzSignIn.DONE -> null
    MusicBrainzSignIn.REFUSED -> appString(R.string.musicbrainz_not_allowed)
    MusicBrainzSignIn.WRONG_KEY -> appString(R.string.musicbrainz_wrong_key)
    MusicBrainzSignIn.PORT_TAKEN -> appString(R.string.musicbrainz_port_taken, MetaBrainzAuth.PORT)
    MusicBrainzSignIn.TIMED_OUT -> appString(R.string.musicbrainz_timed_out)
    MusicBrainzSignIn.OFFLINE -> appString(R.string.musicbrainz_offline)
}

@Composable
private fun fieldModifier() = Modifier.fillMaxWidth().padding(horizontal = if (isClassicLook()) 16.dp else settingsSide(), vertical = 7.dp)

// [said] is read out when it appears
@Composable
private fun Trailing(icon: ImageVector, said: String? = null) =
    Icon(icon, said, Modifier.padding(start = 12.dp).size(20.dp).then(if (said == null) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }), tint = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Problem(text: String) = SettingsCell(10.dp) {
    Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.ErrorOutline, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(horizontal = settingsSide(), vertical = 14.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

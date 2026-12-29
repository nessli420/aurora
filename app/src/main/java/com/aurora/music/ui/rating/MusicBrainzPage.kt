package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Looks3
import androidx.compose.material.icons.filled.Looks4
import androidx.compose.material.icons.filled.LooksOne
import androidx.compose.material.icons.filled.LooksTwo
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.explore.bigText
import com.aurora.music.ui.screens.settings.RowScaffold
import com.aurora.music.ui.screens.settings.SettingsCell
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsNavRow
import com.aurora.music.ui.screens.settings.SettingsRowDivider
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.isClassicLook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder

private const val PORT = "43879"
private const val MUSICBRAINZ_CALLBACK = "http://localhost:$PORT/"
private const val MUSICBRAINZ_APPLICATIONS = "https://metabrainz.org/profile/applications"
private const val HOMEPAGE = "https://auroraplayer.lol"

// an address keeps its order inside arabic and urdu, where its last slash would move to the front
private fun shown(address: String) = "\u2066$address\u2069"

// as the form on metabrainz.org names them
private const val REDIRECT_FIELD = "Redirect URIs"

// what the page of both apps shows; [keys] is the id and secret of the last sign-in, [onOpen] shows an address in the browser
@Composable
internal fun MusicBrainzPage(login: MusicBrainzLogin, keys: Pair<String, String>, onOpen: (String) -> Unit) {
    val name by remember(login) { login.name.map { it.orEmpty() } }.collectAsState(null)
    val refused by login.refused.collectAsState()
    // lives longer than the parts below, so a sign-in isn't cut off when the name shows up
    val scope = rememberCoroutineScope()
    val user = name ?: return
    Column(Modifier.fillMaxWidth()) {
        if (user.isEmpty()) Steps(onOpen) else Account(user, refused, onOpen)
        if (user.isEmpty() || refused) SignIn(login, keys, scope, again = user.isNotEmpty(), onOpen)
        if (user.isNotEmpty()) Disconnect(login, scope)
        Note(appString(R.string.musicbrainz_public))
    }
}

@Composable
private fun Steps(onOpen: (String) -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(0) }
    LaunchedEffect(copied) { if (copied > 0) { delay(2_000); copied = 0 } }
    SettingsSectionTitle(appString(R.string.musicbrainz_get_key))
    SettingsGroup {
        RowScaffold(Icons.Filled.LooksOne, appString(R.string.musicbrainz_create), appString(R.string.musicbrainz_create_summary), { onOpen(MUSICBRAINZ_APPLICATIONS) }) {
            Trailing(Icons.AutoMirrored.Filled.OpenInNew)
        }
        SettingsRowDivider()
        RowScaffold(Icons.Filled.LooksTwo, appString(R.string.musicbrainz_fill_in),
            appString(R.string.musicbrainz_fill_in_summary, "Application Name", "Description", "Homepage", shown(HOMEPAGE)), null) {}
        SettingsRowDivider()
        RowScaffold(Icons.Filled.Looks3, appString(R.string.musicbrainz_redirect, REDIRECT_FIELD), shown(MUSICBRAINZ_CALLBACK), {
            clipboard.setText(AnnotatedString(MUSICBRAINZ_CALLBACK))
            copied++
        }) { Trailing(if (copied > 0) Icons.Filled.Check else Icons.Filled.ContentCopy) }
    }
}

@Composable
private fun Account(name: String, refused: Boolean, onOpen: (String) -> Unit) {
    SettingsSectionTitle(appString(R.string.text_account_85dfa3))
    SettingsGroup {
        RowScaffold(Icons.Filled.Person, name, if (refused) null else appString(R.string.text_connected_c2f9b7), null) {}
        if (refused) Problem(appString(R.string.musicbrainz_refused))
        SettingsRowDivider()
        RowScaffold(Icons.Filled.LibraryMusic, appString(R.string.musicbrainz_your_ratings), appString(R.string.musicbrainz_your_ratings_summary),
            { onOpen("https://musicbrainz.org/user/${URLEncoder.encode(name, "UTF-8").replace("+", "%20")}/ratings") }) {
            Trailing(Icons.AutoMirrored.Filled.OpenInNew)
        }
    }
}

@Composable
private fun SignIn(login: MusicBrainzLogin, keys: Pair<String, String>, scope: CoroutineScope, again: Boolean, onOpen: (String) -> Unit) {
    var id by rememberSaveable { mutableStateOf<String?>(null) }
    var secret by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val clientId = id ?: keys.first
    val clientSecret = secret ?: keys.second

    fun connect() {
        if (clientId.isBlank() || clientSecret.isBlank()) { problem = appString(R.string.musicbrainz_keys_missing); return }
        problem = null
        page = null
        waiting = true
        val last = job
        job = scope.launch {
            // the port is free again only once a cancelled try has ended
            last?.join()
            val outcome = login.signIn(clientId.trim(), clientSecret.trim()) { page = it; onOpen(it) }
            ensureActive()
            problem = outcome.problem()
            waiting = false
        }
    }

    SettingsSectionTitle(appString(R.string.text_connect_b65463))
    SettingsGroup {
        if (waiting) {
            RowScaffold(Icons.Filled.Language, appString(R.string.musicbrainz_waiting), appString(R.string.text_allow_access_in_the_browser_then_return_here_4c48b2), null) {
                CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp), strokeWidth = 2.dp)
            }
            page?.let { address ->
                SettingsRowDivider()
                RowScaffold(Icons.AutoMirrored.Filled.OpenInNew, appString(R.string.musicbrainz_open_again), appString(R.string.musicbrainz_open_again_summary), { onOpen(address) }) {}
            }
            SettingsRowDivider()
            RowScaffold(Icons.Filled.Close, appString(R.string.text_cancel_77dfd2), null, { job?.cancel(); waiting = false }) {}
        } else {
            RowScaffold(if (again) Icons.Filled.Language else Icons.Filled.Looks4, appString(R.string.musicbrainz_copy_keys), appString(R.string.musicbrainz_copy_keys_summary),
                { onOpen(MUSICBRAINZ_APPLICATIONS) }) { Trailing(Icons.AutoMirrored.Filled.OpenInNew) }
            OutlinedTextField(clientId, { id = it; problem = null }, label = { Text(appString(R.string.text_client_id_a766cd)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), modifier = fieldModifier())
            OutlinedTextField(clientSecret, { secret = it; problem = null }, label = { Text(appString(R.string.musicbrainz_client_secret)) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { connect() }), modifier = fieldModifier())
            problem?.let { Problem(it) }
            SettingsNavRow(Icons.Filled.Star, if (!again) appString(R.string.musicbrainz_connect) else appString(R.string.musicbrainz_sign_in_again),
                appString(R.string.musicbrainz_connect_summary), if (again || bigText()) null else appString(R.string.text_connect_b65463), onClick = ::connect)
        }
    }
    if (waiting) Note(appString(R.string.musicbrainz_waiting_note, REDIRECT_FIELD, shown(MUSICBRAINZ_CALLBACK)))
}

@Composable
private fun Disconnect(login: MusicBrainzLogin, scope: CoroutineScope) {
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
    MusicBrainzSignIn.PORT_TAKEN -> appString(R.string.musicbrainz_port_taken, PORT)
    MusicBrainzSignIn.TIMED_OUT -> appString(R.string.musicbrainz_timed_out)
    MusicBrainzSignIn.OFFLINE -> appString(R.string.musicbrainz_offline)
}

@Composable
private fun fieldModifier() = Modifier.fillMaxWidth().padding(horizontal = if (isClassicLook()) 16.dp else settingsSide(), vertical = 7.dp)

@Composable
private fun Trailing(icon: ImageVector) = Icon(icon, null, Modifier.padding(start = 12.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Problem(text: String) = SettingsCell(10.dp) {
    Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.ErrorOutline, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(horizontal = settingsSide(), vertical = 14.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

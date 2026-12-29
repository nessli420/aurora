package com.aurora.music.data.remote

import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.artwork.CoverArtClient
import com.aurora.music.data.settings.IntegrationSettings
import com.aurora.music.playback.network.BoundedHttpServer
import com.aurora.music.playback.network.HttpRequest
import com.aurora.music.playback.network.HttpResponse
import com.aurora.music.util.AppLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

// what the browser shows at the end; [open] is the button that leads back to the app, on android only
data class SignInPage(val title: String, val text: String, val open: String = "")

// signs in with a key the person made on metabrainz.org
class MetaBrainzAuth(
    private val settings: IntegrationSettings,
    private val scope: CoroutineScope,
    // a file android's own backups leave out: without it the login was copied here from another phone. null on desktop
    private val mark: File?,
    // the address that opens the app from the browser, null on desktop
    private val returnTo: String? = null,
    // null while aurora still has to finish it, which only android asks for
    private val page: (worked: Boolean?) -> SignInPage = ::englishPage,
    private val port: Int = PORT,
    private val server: String = "https://metabrainz.org",
    private val waitMs: Long = 10 * 60_000L,
    private val retryMs: Long = 30_000,
    client: OkHttpClient? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : MusicBrainzLogin {
    // giving up on a slow answer loses the login that comes with it
    private val http by lazy { (client ?: AuroraHttp.base).newBuilder().followRedirects(false).readTimeout(60, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build() }

    // held by whatever changes the login
    private val lock = Mutex()
    private var asking: Deferred<Result<String?>>? = null
    // renewed, but the disk didn't take it yet
    private var unsaved: MusicBrainzAccount? = null
    @Volatile private var closing = false
    // holds the port of the newest sign-in
    @Volatile private var listening: Job? = null

    override val name: Flow<String?> = settings.musicBrainz.map { it.username }.distinctUntilChanged()
    override val refused: StateFlow<Boolean> = settings.musicBrainz.map { it.username != null && it.refreshToken.isEmpty() }
        .stateIn(scope, SharingStarted.Eagerly, false)

    override suspend fun signIn(clientId: String, clientSecret: String, open: (String) -> Unit): MusicBrainzSignIn = coroutineScope {
        val keys = clientId.trim() to clientSecret.trim()
        if (keys.first.isEmpty() || keys.second.isEmpty()) return@coroutineScope MusicBrainzSignIn.WRONG_KEY
        val verifier = SpotifyAuth.newVerifier()
        val state = SpotifyAuth.newVerifier()
        val answer = CompletableDeferred<HttpUrl>()
        val result = CompletableDeferred<MusicBrainzSignIn>()
        val shown = CompletableDeferred<Unit>()
        // the page waits for the result, so its limit is longer than the requests behind it
        val local = BoundedHttpServer({ receive(it, state, answer, result, shown) }, requestTimeoutMillis = 120_000)
        // a cancelled one lets go of it in a moment
        listening?.takeIf { it.isCancelled }?.join()
        val started = CompletableDeferred<Int>()
        // ends as soon as the sign-in is cancelled, while the answer to a code that was sent can take a minute more
        val serving = launch(Dispatchers.IO) {
            try {
                started.completeWith(runCatching { local.start(InetAddress.getByName("127.0.0.1"), port) })
                awaitCancellation()
            } finally {
                local.close()
            }
        }
        listening = serving
        try {
            val callback = try {
                "http://localhost:${started.await()}/"
            } catch (_: IOException) {
                return@coroutineScope MusicBrainzSignIn.PORT_TAKEN
            }
            open(authorizeUrl(keys.first, callback, verifier, state))
            val url = withTimeoutOrNull(waitMs) { answer.await() } ?: return@coroutineScope MusicBrainzSignIn.TIMED_OUT
            val outcome = exchange(url.queryParameter("code"), keys, callback, verifier)
            result.complete(outcome)
            // closing the server right away would cut the page off
            withTimeoutOrNull(5_000) { shown.await(); delay(300) }
            outcome
        } finally {
            serving.cancel()
        }
    }

    private fun authorizeUrl(clientId: String, callback: String, verifier: String, state: String): String =
        "$server/oauth2/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", callback)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", SpotifyAuth.challenge(verifier))
            .addQueryParameter("scope", SCOPES)
            .addQueryParameter("state", state)
            .build().toString()

    private fun receive(
        request: HttpRequest, state: String, answer: CompletableDeferred<HttpUrl>, result: CompletableDeferred<MusicBrainzSignIn>, shown: CompletableDeferred<Unit>,
    ): HttpResponse {
        val url = "http://localhost${request.path}".toHttpUrlOrNull()
        if (request.method != "GET" || url?.encodedPath != "/") return HttpResponse(404)
        // an old tab or another site can't end a sign-in that isn't theirs
        if (url.queryParameter("state") != state) return respond(400, html(page(false), false, null))
        answer.complete(url)
        // android keeps an app behind the browser offline, so there the page brings aurora to the front first
        val worked = if (returnTo != null && url.queryParameter("code") != null) null else runBlocking { result.await() } == MusicBrainzSignIn.DONE
        return respond(200, html(page(worked), worked, returnTo)) { shown.complete(Unit) }
    }

    private suspend fun exchange(code: String?, keys: Pair<String, String>, callback: String, verifier: String): MusicBrainzSignIn {
        if (code == null) return MusicBrainzSignIn.REFUSED
        val answer = try {
            untilSent { ask(keys, "grant_type" to "authorization_code", "code" to code, "redirect_uri" to callback, "code_verifier" to verifier) }
        } catch (_: IOException) {
            return MusicBrainzSignIn.OFFLINE
        }
        when (answer.text("error")) {
            null -> {}
            "invalid_client", "unauthorized_client" -> return MusicBrainzSignIn.WRONG_KEY
            else -> return MusicBrainzSignIn.REFUSED
        }
        val account = answer.account(MusicBrainzAccount())
        val named = account.copy(username = username(account.token).orEmpty())
        val saved = change {
            // what is on the disk stays the login in use until this one is there
            try { settings.saveMusicBrainz(named, keys).also { if (it) { unsaved = null; markHere() } } } catch (_: IOException) { false }
        }
        return if (saved) MusicBrainzSignIn.DONE else MusicBrainzSignIn.OFFLINE
    }

    // without an address or a connection nothing was sent, so the code is still good
    private suspend fun <T> untilSent(ask: suspend () -> T): T {
        val started = System.nanoTime()
        while (true) try {
            return ask()
        } catch (e: IOException) {
            if (e !is UnknownHostException && e !is ConnectException || System.nanoTime() - started > retryMs * 1_000_000) throw e
            delay(500)
        }
    }

    override suspend fun signOut() {
        val (login, keys) = change {
            val old = unsaved ?: login()
            // still connected then, and the settings told that they couldn't be saved
            if (!settings.clearMusicBrainz()) return@change null
            unsaved = null
            mark?.delete()
            old to settings.musicBrainzKeys.first()
        } ?: return
        if (login.refreshToken.isEmpty()) return
        scope.launch {
            try {
                post("revoke", keys, "token" to login.refreshToken, "token_type_hint" to "refresh_token") {}
            } catch (_: IOException) {
                // forgotten here, which is what counts
            }
        }
    }

    // runs in the app's scope, so whoever leaves the page doesn't stop it for the others
    override suspend fun token(): String? = synchronized(this) {
        asking?.takeIf { it.isActive } ?: scope.async { runCatching { change { current() } } }.also { asking = it }
    }.await().getOrThrow()

    override suspend fun tokenRefused(token: String) = change {
        val login = settings.musicBrainz.first()
        if (login.token == token) settings.saveMusicBrainz(login.copy(expiresAt = 0))
    }

    // before the app and its settings close: a renewed login that comes later is lost
    fun close() {
        closing = true
        runBlocking { withTimeoutOrNull(5_000) { lock.withLock {} } }
    }

    // once begun it runs to its end: a renewed login that isn't saved is lost
    private suspend fun <T> change(work: suspend () -> T): T = lock.withLock { withContext(NonCancellable + Dispatchers.IO) { work() } }

    private suspend fun current(): String? {
        unsaved?.let { save(it) }
        unsaved = null
        val login = login()
        if (login.refreshToken.isEmpty()) return null
        if (now() < login.expiresAt) return tokenOf(login)
        if (closing) throw IOException("Aurora is closing")
        // a refresh token works once, so a full disk has to show before it is sent
        save(login.copy(expiresAt = now()))
        val answer = ask(settings.musicBrainzKeys.first(), "grant_type" to "refresh_token", "refresh_token" to login.refreshToken)
        answer.text("error")?.let { error ->
            AppLog.w("MetaBrainz", "The login was refused: $error")
            settings.saveMusicBrainz(MusicBrainzAccount(login.username))
            return null
        }
        val renewed = answer.account(login)
        unsaved = renewed
        save(renewed)
        unsaved = null
        return tokenOf(renewed)
    }

    // the name doesn't always come with the login
    private suspend fun tokenOf(login: MusicBrainzAccount): String {
        if (login.username.isNullOrEmpty()) username(login.token)?.let { settings.saveMusicBrainz(login.copy(username = it)) }
        return login.token
    }

    private suspend fun save(login: MusicBrainzAccount) {
        if (!settings.saveMusicBrainz(login)) throw IOException("The MusicBrainz login could not be saved")
    }

    private suspend fun login(): MusicBrainzAccount {
        val saved = settings.musicBrainz.first()
        if (saved.refreshToken.isEmpty() || mark?.exists() != false) return saved
        // using it here would sign the phone it came from out
        return MusicBrainzAccount(saved.username).also { settings.saveMusicBrainz(it) }
    }

    private fun markHere() {
        mark?.apply { parentFile?.mkdirs(); createNewFile() }
    }

    // either a login or an [error]; a busy server or the login page of a hotel says nothing about it and throws
    private suspend fun ask(keys: Pair<String, String>, vararg form: Pair<String, String>): JsonObject = post("token", keys, *form) { response ->
        response.json()?.takeIf { if (response.isSuccessful) it.text("access_token") != null else response.code in 400..401 && it.text("error") != null }
            ?: throw IOException("MetaBrainz answered ${response.code}")
    }

    private suspend fun username(token: String): String? = try {
        withContext(Dispatchers.IO) {
            http.answer(request("userinfo").header("Authorization", "Bearer $token").build()) { it.json()?.text("username") }
        }
    } catch (_: IOException) {
        null
    }

    private suspend fun <T> post(path: String, keys: Pair<String, String>, vararg form: Pair<String, String>, read: (Response) -> T): T {
        val body = FormBody.Builder().apply { (form.asList() + listOf("client_id" to keys.first, "client_secret" to keys.second)).forEach { (name, value) -> add(name, value) } }.build()
        return withContext(Dispatchers.IO) { http.answer(request(path).post(Once(body)).build(), read) }
    }

    private fun request(path: String) = Request.Builder().url("$server/oauth2/$path").header("User-Agent", CoverArtClient.USER_AGENT)

    private fun JsonObject.account(before: MusicBrainzAccount) = MusicBrainzAccount(
        before.username, text("access_token").orEmpty(), text("refresh_token") ?: before.refreshToken,
        // a little early, so it doesn't run out on the way
        now() + ((text("expires_in")?.toLongOrNull() ?: 3_600) - 60) * 1_000,
    )

    // okhttp sends a request again when the connection breaks, and the second refresh token would sign everything out
    private class Once(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    companion object {
        const val PORT = 43_879
        // what the person enters as the callback when making the key
        const val CALLBACK = "http://localhost:$PORT/"
        const val APP_LINK = "aurora://musicbrainz"
        private const val SCOPES = "profile musicbrainz:rating"
    }
}

private fun Response.json(): JsonObject? = runCatching { JsonParser.parseString(body?.string()).asJsonObject }.getOrNull()
private fun JsonObject.text(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString?.ifBlank { null }

private fun englishPage(worked: Boolean?) = when (worked) {
    null -> SignInPage("Almost done", "Go back to Aurora to finish connecting to MusicBrainz.", "Open Aurora")
    true -> SignInPage("Connected to MusicBrainz", "You can close this page and go back to Aurora.", "Open Aurora")
    false -> SignInPage("Not connected", "Aurora couldn’t connect to your MusicBrainz account. Go back to Aurora and try again.", "Open Aurora")
}

private fun respond(status: Int, html: String, written: () -> Unit = {}): HttpResponse {
    val bytes = html.toByteArray()
    return HttpResponse(status, mapOf("Content-Type" to "text/html; charset=utf-8"), bytes, writeBody = { out -> out.write(bytes); out.flush(); written() })
}

private fun html(page: SignInPage, worked: Boolean?, returnTo: String?): String {
    fun safe(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    val button = if (returnTo == null || page.open.isBlank()) "" else """<a href="${safe(returnTo)}">${safe(page.open)}</a>"""
    val mark = when (worked) { null -> "M15 23.3a.7.7 0 1 0 .01 0M24 23.3a.7.7 0 1 0 .01 0M33 23.3a.7.7 0 1 0 .01 0"; true -> "M15 25l6.5 6.5L33.5 18"; false -> "M17.5 17.5l13 13M30.5 17.5l-13 13" }
    // the address holds the code, which has no place in the history
    val script = "history.replaceState(null,'','/');" + returnTo?.let { "location.href='$it'" }.orEmpty()
    return """<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="light dark">
<title>${safe(page.title)}</title>
<style>
:root{--back:#fbf8f9;--ink:#1b1418;--soft:#6a5d64;--rose:#c7245c}
@media(prefers-color-scheme:dark){:root{--back:#0e0a0d;--ink:#f6f0f3;--soft:#b3a5ac;--rose:#ff2e7e}}
*{box-sizing:border-box;margin:0}
body{min-height:100vh;display:grid;place-items:center;padding:32px 24px;background:var(--back);color:var(--ink);font:17px/1.5 system-ui,sans-serif}
main{max-width:26rem;text-align:center}
svg{width:56px;margin-bottom:24px;fill:none;stroke:var(--rose);stroke-width:2.5;stroke-linecap:round;stroke-linejoin:round}
h1{font-size:1.75rem;line-height:1.2;font-weight:650;letter-spacing:-.015em;text-wrap:balance}
p{margin-top:12px;color:var(--soft);text-wrap:pretty}
a{display:inline-block;margin-top:32px;padding:13px 28px;border-radius:24px;background:var(--ink);color:var(--back);font-weight:600;line-height:22px;text-decoration:none}
a:focus-visible{outline:3px solid var(--rose);outline-offset:3px}
</style></head>
<body><main><svg viewBox="0 0 48 48" aria-hidden="true"><circle cx="24" cy="24" r="21"/><path d="$mark"/></svg><h1 dir="auto">${safe(page.title)}</h1><p dir="auto">${safe(page.text)}</p>$button</main>
<script>$script</script></body></html>"""
}

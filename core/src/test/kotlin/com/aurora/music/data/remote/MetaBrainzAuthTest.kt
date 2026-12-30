package com.aurora.music.data.remote

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MetaBrainzAuthTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val site = Site()
    private val web = MockWebServer().apply { dispatcher = site; start() }
    private val disk = Disk(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "aurora_settings.preferences_pb") })
    private val settings by lazy { SettingsStore(disk, tmp.root, tmp.root) }
    @Volatile private var time = 1_800_000_000_000L
    private val browser = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

    @After fun stop() { scope.cancel(); web.shutdown() }

    // answers like metabrainz.org: a refresh token works once, and one that comes back ends every login of the app
    private inner class Site : Dispatcher() {
        val forms = CopyOnWriteArrayList<Map<String, String>>()
        val live = CopyOnWriteArrayList<String>()
        val spent = CopyOnWriteArrayList<String>()
        val revoked = CopyOnWriteArrayList<String>()
        @Volatile var challenge = ""
        @Volatile var delayMs = 0L
        @Volatile var instead: MockResponse? = null
        @Volatile var nameless = false
        private var made = 0
        val refreshes get() = forms.count { it["grant_type"] == "refresh_token" }

        @Synchronized private fun tokens(): MockResponse {
            made++
            live += "mebr_refresh$made"
            return json(200, """{"access_token":"meba_access$made","token_type":"Bearer","expires_in":3600,"refresh_token":"mebr_refresh$made","scope":"profile musicbrainz:rating"}""")
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.path == "/oauth2/userinfo") return if (nameless) json(503, "busy") else if (request.getHeader("Authorization").orEmpty().startsWith("Bearer meba_"))
                json(200, """{"sub":"12345","username":"alice","member_since":null}""") else json(403, """{"error":"invalid access token"}""")
            val form = "http://x/?${request.body.readUtf8()}".toHttpUrl().let { url -> url.queryParameterNames.associateWith { url.queryParameter(it).orEmpty() } }
            forms += form
            if (delayMs > 0) Thread.sleep(delayMs)
            instead?.let { return it }
            if (form["client_id"] != "id" || form["client_secret"] != "mebs_secret") return json(401, """{"error":"invalid_client"}""")
            if (request.path == "/oauth2/revoke") { revoked += form.getValue("token"); return MockResponse() }
            if (form["grant_type"] == "authorization_code") return if (form["code"] == "good" && SpotifyAuth.challenge(form.getValue("code_verifier")) == challenge) tokens()
                else json(400, """{"error":"invalid_grant","error_description":"Invalid 'code' in request."}""")
            val token = form.getValue("refresh_token")
            return when {
                live.remove(token) -> { spent += token; tokens() }
                token in spent -> { live.clear(); json(400, """{"error":"invalid_request","error_description":"'refresh_token' in request was already revoked."}""") }
                else -> json(400, """{"error":"invalid_grant"}""")
            }
        }
    }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private class Disk(private val store: DataStore<Preferences>) : DataStore<Preferences> {
        @Volatile var full = false
        // the save after this many good ones fails
        @Volatile var savesLeft = Int.MAX_VALUE
        override val data get() = store.data
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (full || savesLeft-- <= 0) throw IOException("There is not enough space on the disk")
            return store.updateData(transform)
        }
    }

    private fun auth(mark: File? = null, returnTo: String? = null, port: Int = 0, waitMs: Long = 20_000, retryMs: Long = 20_000, client: OkHttpClient? = null) =
        MetaBrainzAuth(settings, scope, mark, returnTo, { SignInPage(when (it) { null -> "Almost done"; true -> "Connected"; false -> "Not connected" }, "", "Open Aurora") }, port, server = "http://localhost:${web.port}", waitMs = waitMs, retryMs = retryMs, client = client, now = { time })

    private fun cutOff(isCutOff: () -> Boolean) = OkHttpClient.Builder().dns(object : Dns {
        override fun lookup(hostname: String) = if (isCutOff()) throw UnknownHostException(hostname) else Dns.SYSTEM.lookup(hostname)
    }).build()

    private val pages = CopyOnWriteArrayList<String>()

    private fun callback(asked: HttpUrl, vararg query: Pair<String, String?>): HttpUrl =
        asked.queryParameter("redirect_uri")!!.toHttpUrl().newBuilder().apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }.build()

    private fun visit(url: HttpUrl): Int = browser.newCall(Request.Builder().url(url).build()).execute().use { pages += it.body!!.string(); it.code }

    // what a person who agrees does
    private fun agree(address: String) {
        val asked = address.toHttpUrl()
        site.challenge = asked.queryParameter("code_challenge").orEmpty()
        // cancelling cuts the page off
        scope.launch { try { visit(callback(asked, "code" to "good", "state" to asked.queryParameter("state"))) } catch (_: IOException) {} }
    }

    private suspend fun signedIn(auth: MetaBrainzAuth = auth()) = auth.also { assertEquals(MusicBrainzSignIn.DONE, it.signIn("id", "mebs_secret", ::agree)) }
    // windows can lock the settings file while it is being replaced
    private suspend fun until(check: suspend () -> Boolean) = withTimeout(10_000) { while (!(try { check() } catch (_: IOException) { false })) delay(5) }
    private fun offline(work: suspend () -> Unit) { assertThrows(IOException::class.java) { runBlocking { work() } } }
    private fun anHourLater() { time += 3_600_000 }

    @Test fun signsInWithTheOwnKey() = runBlocking {
        val auth = auth()
        assertNull(auth.name.first())
        lateinit var asked: HttpUrl
        assertEquals(MusicBrainzSignIn.DONE, auth.signIn(" id ", "mebs_secret\n") { asked = it.toHttpUrl(); agree(it) })
        assertEquals("/oauth2/authorize", asked.encodedPath)
        assertEquals("profile musicbrainz:rating", asked.queryParameter("scope"))
        assertEquals("S256", asked.queryParameter("code_challenge_method"))
        assertTrue(asked.toString(), Regex("http://localhost:\\d+/").matches(asked.queryParameter("redirect_uri")!!))
        assertFalse("secret" in asked.toString())
        assertEquals(asked.queryParameter("redirect_uri"), site.forms.single()["redirect_uri"])

        assertEquals("alice", auth.name.first())
        assertFalse(auth.refused.value)
        assertEquals("meba_access1", auth.token())
        assertEquals("id" to "mebs_secret", settings.musicBrainzKeys.first())
        assertEquals(0, site.refreshes)
        until { pages.size == 1 }
        assertTrue(pages.single(), "Connected" in pages.single() && "aurora://" !in pages.single())
        // nothing listens any more
        assertThrows(IOException::class.java) { visit(callback(asked)) }
        Unit
    }

    // android 15 cuts an app off soon after the browser is in front of it
    @Test fun thePageOpensTheAppOnAndroidBeforeTheCodeIsUsed() = runBlocking {
        signedIn(auth(returnTo = MetaBrainzAuth.APP_LINK, client = cutOff { pages.isEmpty() }))
        assertTrue(pages.single(), "location.href='aurora://musicbrainz'" in pages.single() && "href=\"aurora://musicbrainz\"" in pages.single())
        assertTrue(pages.single(), "Almost done" in pages.single())
    }

    @Test fun aCodeThatWasNeverSentIsTriedAgainForAWhile() = runBlocking {
        val tries = AtomicInteger()
        signedIn(auth(client = cutOff { tries.incrementAndGet() < 3 }))
        assertEquals(1, site.forms.size)
        assertEquals(MusicBrainzSignIn.OFFLINE, auth(client = cutOff { true }, retryMs = 100).signIn("id", "mebs_secret", ::agree))
    }

    @Test fun anAnswerWithAnotherStateIsNotTakenAndTheRightOneStillIs() = runBlocking {
        val auth = auth()
        val codes = CopyOnWriteArrayList<Int>()
        val result = auth.signIn("id", "mebs_secret") { address ->
            scope.launch {
                val asked = address.toHttpUrl()
                codes += visit(callback(asked, "code" to "forged", "state" to "other"))
                codes += visit(callback(asked, "error" to "access_denied"))
                codes += visit(callback(asked).newBuilder().addPathSegment("favicon.ico").build())
                assertTrue(site.forms.isEmpty())
                agree(address)
            }
        }
        assertEquals(MusicBrainzSignIn.DONE, result)
        assertEquals(listOf(400, 400, 404), codes)
        assertTrue(pages.first(), "Not connected" in pages.first())
    }

    @Test fun sayingNoIsARefusal() = runBlocking {
        val auth = auth(returnTo = MetaBrainzAuth.APP_LINK)
        val result = auth.signIn("id", "mebs_secret") { address ->
            val asked = address.toHttpUrl()
            scope.launch { visit(callback(asked, "error" to "access_denied", "state" to asked.queryParameter("state"))) }
        }
        assertEquals(MusicBrainzSignIn.REFUSED, result)
        until { pages.size == 1 }
        assertTrue("Not connected" in pages.single())
        assertNull(auth.name.first())
        assertNull(auth.token())
        assertTrue(site.forms.isEmpty())
    }

    @Test fun aPortSomebodyElseUsesIsToldAndIsFreeAgainAfterEverySignIn() = runBlocking {
        val taken = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val auth = auth(port = taken.localPort)
        assertEquals(MusicBrainzSignIn.PORT_TAKEN, auth.signIn("id", "mebs_secret") { error("no page without a way back") })
        taken.close()
        repeat(3) { signedIn(auth) }
    }

    @Test fun waitsOnlySoLong() = runBlocking {
        lateinit var asked: HttpUrl
        assertEquals(MusicBrainzSignIn.TIMED_OUT, auth(waitMs = 200).signIn("id", "mebs_secret") { asked = it.toHttpUrl() })
        assertThrows(IOException::class.java) { visit(callback(asked)) }
        Unit
    }

    @Test fun leavingTheSignInStopsListening() = runBlocking {
        var asked: HttpUrl? = null
        val auth = auth()
        val job = scope.launch { auth.signIn("id", "mebs_secret") { asked = it.toHttpUrl() } }
        until { asked != null }
        job.cancelAndJoin()
        assertThrows(IOException::class.java) { visit(callback(asked!!)) }
        Unit
    }

    // a code that was sent holds on until it is answered
    @Test fun connectingAgainRightAfterCancellingWorks() = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val auth = auth(port = port)
        site.delayMs = 4_000
        repeat(3) { round ->
            val job = scope.launch { auth.signIn("id", "mebs_secret", ::agree) }
            until { site.forms.size == round + 1 }
            job.cancel()
            if (round > 0) return@repeat
            // also for others
            until { runCatching { ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).close() }.isSuccess }
            assertFalse(job.isCompleted)
        }
        site.delayMs = 0
        val began = System.nanoTime()
        signedIn(auth)
        assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
        assertEquals("alice", auth.name.first())
    }

    @Test fun aWrongKeyAndNoConnectionAreToldApart() = runBlocking {
        val auth = auth()
        assertEquals(MusicBrainzSignIn.WRONG_KEY, auth.signIn("id", " ", ::agree))
        assertEquals(MusicBrainzSignIn.WRONG_KEY, auth.signIn("id", "typo", ::agree))
        for (answer in listOf(json(503, "busy"), json(429, "{}"), json(200, "<html>Welcome to the hotel</html>"), MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))) {
            site.instead = answer
            assertEquals(answer.status, MusicBrainzSignIn.OFFLINE, auth.signIn("id", "mebs_secret", ::agree))
        }
        assertNull(auth.name.first())
        assertEquals("", settings.musicBrainzKeys.first().second)
    }

    @Test fun manyCallersAtOnceCauseOneRefresh() = runBlocking {
        val auth = signedIn()
        anHourLater()
        site.delayMs = 200
        assertEquals(setOf("meba_access2"), List(20) { async(Dispatchers.IO) { auth.token() } }.awaitAll().toSet())
        assertEquals(1, site.refreshes)
        assertEquals("mebr_refresh2", settings.musicBrainz.first().refreshToken)
    }

    @Test fun manyCallersWithoutAConnectionAskOnceToo() = runBlocking {
        val auth = signedIn()
        anHourLater()
        site.delayMs = 300
        site.instead = json(503, "busy")
        val failures = List(20) { async(Dispatchers.IO) { runCatching { auth.token() }.exceptionOrNull() } }.awaitAll()
        assertTrue(failures.all { it is IOException })
        assertEquals(1, site.refreshes)
    }

    @Test fun somebodyWhoLeavesDoesNotStopTheRefresh() = runBlocking {
        val auth = signedIn()
        anHourLater()
        site.delayMs = 300
        val job = scope.launch { auth.token() }
        until { site.refreshes == 1 }
        job.cancelAndJoin()
        until { settings.musicBrainz.first().refreshToken == "mebr_refresh2" }
        assertEquals("meba_access2", auth.token())
        assertEquals(1, site.refreshes)
    }

    @Test fun aSlowAnswerIsWaitedFor() = runBlocking {
        val auth = signedIn(auth(client = OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).build()))
        anHourLater()
        site.delayMs = 1_000
        assertEquals("meba_access2", auth.token())
    }

    @Test fun closingTheAppWaitsForARunningRefreshAndStartsNoOther() = runBlocking {
        val auth = signedIn()
        anHourLater()
        site.delayMs = 500
        scope.launch { auth.token() }
        until { site.refreshes == 1 }
        auth.close()
        assertEquals("mebr_refresh2", settings.musicBrainz.first().refreshToken)
        anHourLater()
        offline { auth.token() }
        assertEquals(1, site.refreshes)
    }

    @Test fun aNameThatDidNotComeIsAskedForAgain() = runBlocking {
        site.nameless = true
        val auth = signedIn()
        assertEquals("meba_access1", auth.token())
        assertEquals("", auth.name.first())
        site.nameless = false
        assertEquals("meba_access1", auth.token())
        assertEquals("alice", auth.name.first())
        assertEquals(0, site.refreshes)
    }

    @Test fun beingOfflineIsNoRefusal() = runBlocking {
        val auth = signedIn()
        anHourLater()
        for (answer in listOf(json(503, "busy"), json(429, """{"error":"slow_down"}"""), json(400, "<html>"), json(302, "").setHeader("Location", "/elsewhere"))) {
            site.instead = answer
            offline { auth.token() }
        }
        assertFalse(auth.refused.value)
        assertEquals("alice", auth.name.first())
        site.instead = null
        assertEquals("meba_access2", auth.token())
    }

    // the server would take the second one for a stolen token
    @Test fun aBrokenConnectionNeverSendsTheRefreshTwice() = runBlocking {
        val auth = signedIn()
        anHourLater()
        site.instead = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        offline { auth.token() }
        assertEquals(1, site.refreshes)
    }

    @Test fun aFullDiskShowsBeforeTheRefreshTokenIsSpent() = runBlocking {
        val auth = signedIn()
        anHourLater()
        disk.full = true
        offline { auth.token() }
        assertEquals(0, site.refreshes)
        disk.full = false
        // also for an app that was closed meanwhile
        assertEquals("meba_access2", auth().token())
        assertTrue("mebr_refresh1" in site.spent && site.live == listOf("mebr_refresh2"))
    }

    @Test fun aRenewedLoginThatWasNotSavedIsKeptAndSavedBeforeItIsUsed() = runBlocking {
        val auth = signedIn()
        anHourLater()
        disk.savesLeft = 1
        offline { auth.token() }
        assertEquals(1, site.refreshes)
        assertEquals("mebr_refresh1", settings.musicBrainz.first().refreshToken)
        offline { auth.token() }
        assertEquals(MusicBrainzSignIn.OFFLINE, auth.signIn("id", "mebs_secret", ::agree))
        disk.savesLeft = Int.MAX_VALUE
        assertEquals("meba_access2", auth.token())
        assertEquals("mebr_refresh2", settings.musicBrainz.first().refreshToken)
        assertEquals("nothing was sent twice", 1, site.refreshes)
        assertFalse(auth.refused.value)
        anHourLater()
        assertEquals("meba_access4", auth.token())
    }

    @Test fun aRefusedRefreshStaysUntilTheNextSignIn() = runBlocking {
        val auth = signedIn()
        anHourLater()
        // somebody else used it
        site.live.clear(); site.spent += "mebr_refresh1"
        assertNull(auth.token())
        until { auth.refused.value }
        assertEquals("alice", auth.name.first())
        assertNull(auth.token())
        assertEquals("asked once", 1, site.refreshes)

        val restarted = auth()
        until { restarted.refused.value }
        assertNull(restarted.token())
        assertEquals("id" to "mebs_secret", settings.musicBrainzKeys.first())
        signedIn(restarted)
        until { !restarted.refused.value }
        assertEquals("meba_access2", restarted.token())
    }

    @Test fun aRestartGoesOnWithWhatWasSaved() = runBlocking {
        signedIn()
        assertEquals("meba_access1", auth().token())
        assertEquals(0, site.refreshes)
        anHourLater()
        assertEquals("meba_access2", auth().token())
        assertEquals("meba_access2", auth().token())
        assertEquals(1, site.refreshes)
    }

    @Test fun aTokenTurnedAwayIsRenewedUnlessItIsAnOldOne() = runBlocking {
        val auth = signedIn()
        auth.tokenRefused("meba_access1")
        assertEquals("meba_access2", auth.token())
        auth.tokenRefused("meba_access1")
        assertEquals("meba_access2", auth.token())
        assertEquals(1, site.refreshes)
    }

    @Test fun signingOutForgetsFirstAndThenRevokes() = runBlocking {
        val auth = signedIn()
        site.delayMs = 200
        auth.signOut()
        assertNull(auth.name.first())
        assertNull(auth.token())
        assertEquals(MusicBrainzAccount(), settings.musicBrainz.first())
        assertEquals("the key stays for the next time", "id" to "mebs_secret", settings.musicBrainzKeys.first())
        until { site.revoked.toList() == listOf("mebr_refresh1") }
        assertFalse(auth.refused.value)
    }

    @Test fun signingOutWorksWithoutAConnection() = runBlocking {
        val auth = signedIn()
        web.shutdown()
        auth.signOut()
        assertNull(auth.name.first())
    }

    @Test fun signingOutThatWasNotSavedRevokesNothingAndCanBeTriedAgain() = runBlocking {
        val auth = signedIn(auth(File(tmp.root, "no-backup/musicbrainz")))
        disk.full = true
        auth.signOut()
        delay(200)
        assertTrue(site.revoked.isEmpty())
        disk.full = false
        assertEquals("alice", auth.name.first())
        assertEquals("meba_access1", auth.token())
        auth.signOut()
        assertNull(auth.name.first())
        until { site.revoked.toList() == listOf("mebr_refresh1") }
    }

    @Test fun aSignInThatCouldNotBeSavedIsNotDone() = runBlocking {
        val auth = auth()
        disk.full = true
        assertNotEquals(MusicBrainzSignIn.DONE, auth.signIn("id", "mebs_secret", ::agree))
        assertNull(auth.name.first())
        assertNull(auth.token())
    }

    // android copies the settings to a new phone by itself, but not the mark
    @Test fun aLoginCopiedToAnotherPhoneIsNeverUsedThere() = runBlocking {
        val mark = File(tmp.root, "no-backup/musicbrainz")
        signedIn(auth(mark))
        assertTrue(mark.exists())
        assertEquals("meba_access1", auth(mark).token())

        val other = auth(File(tmp.root, "other-phone/musicbrainz"))
        anHourLater()
        assertNull(other.token())
        until { other.refused.value }
        assertEquals("alice", other.name.first())
        other.signOut()
        delay(200)
        assertEquals(0, site.refreshes)
        assertTrue(site.revoked.isEmpty())
        assertEquals(listOf("mebr_refresh1"), site.live.toList())
    }

    @Test fun aCopiedLoginStaysUnusedAfterASignInThatWasNotSaved() = runBlocking {
        signedIn(auth(File(tmp.root, "no-backup/musicbrainz")))
        val other = auth(File(tmp.root, "other-phone/musicbrainz"))
        disk.full = true
        assertEquals(MusicBrainzSignIn.OFFLINE, other.signIn("id", "mebs_secret", ::agree))
        disk.full = false
        anHourLater()
        assertNull(other.token())
        assertEquals(0, site.refreshes)
    }
}

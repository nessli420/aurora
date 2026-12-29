package com.aurora.music.data.remote

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.LastfmScrobbler
import com.aurora.music.data.ListenBrainzScrobbler
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SubmitResult
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class ScrobbleClientsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun stop() = scope.cancel()

    private fun http(answer: (Request) -> Pair<Int, String>) = OkHttpClient.Builder().addInterceptor { chain ->
        val (code, body) = answer(chain.request())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun settings() = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "aurora_settings.preferences_pb") }, tmp.root, tmp.root)
    private fun song(id: String) = Song(id, id, "Artist", "Album", "", 200)
    private suspend fun until(check: suspend () -> Boolean) = withTimeout(10_000) { while (!check()) delay(5) }

    @Test fun lastfmTellsARefusedLoginFromARefusedListenAndABusyServer() = runBlocking {
        suspend fun answer(code: Int, body: String) = LastfmClient("key", "secret", http { code to body }).scrobble("session", "Artist", "Song", null, 1_800_000_000)
        listOf(4, 9, 10, 13, 14, 26).forEach { assertEquals("code $it", SubmitResult.UNAUTHORIZED, answer(403, """{"error":$it,"message":"-"}""")) }
        listOf(8, 11, 16, 29).forEach { assertEquals("code $it", SubmitResult.RETRY, answer(400, """{"error":$it,"message":"-"}""")) }
        assertEquals(SubmitResult.RETRY, answer(503, "busy"))
        assertEquals(SubmitResult.REJECTED, answer(400, """{"error":6,"message":"-"}"""))
        assertEquals(SubmitResult.SENT, answer(200, """{"scrobbles":{}}"""))
    }

    @Test fun listenBrainzTellsARefusedLoginFromARefusedListenAndABusyServer() = runBlocking {
        val answers = listOf(401, 400, 429, 503, 200).map { code -> ListenBrainzClient(http { code to if (code == 200) """{"status":"ok"}""" else "{}" }).listen("token", "Artist", "Song", null, 1_800_000_000) }
        assertEquals(listOf(SubmitResult.UNAUTHORIZED, SubmitResult.REJECTED, SubmitResult.RETRY, SubmitResult.RETRY, SubmitResult.SENT), answers)
    }

    @Test fun connectingListenBrainzAgainSendsWhatWaitedButOnlyToTheSamePerson() = runBlocking<Unit> {
        val accepted = CopyOnWriteArrayList<String>()
        val sent = CopyOnWriteArrayList<String>()
        val client = ListenBrainzClient(http { request ->
            val token = request.header("Authorization").orEmpty().removePrefix("Token ")
            when {
                request.url.encodedPath.endsWith("validate-token") -> 200 to """{"valid":true,"user_name":"${token.substringBefore('-')}"}"""
                token !in accepted -> 401 to "{}"
                else -> { sent += token + " " + Buffer().also { request.body!!.writeTo(it) }.readUtf8().substringAfter("\"track_name\":\"").substringBefore('"'); 200 to """{"status":"ok"}""" }
            }
        })
        val settings = settings()
        settings.saveListenBrainz("alice-1", "alice")
        val scrobbler = ListenBrainzScrobbler(settings, scope, client)
        until { scrobbler.isConnected }
        val now = System.currentTimeMillis()
        listOf("a", "b").forEach { scrobbler.scrobble(song(it), now) }
        until { scrobbler.loginRefused.value }

        accepted += "alice-2"
        assertTrue(scrobbler.connect("alice-2"))
        until { sent.size == 2 && !scrobbler.loginRefused.value }
        assertEquals(setOf("alice-2 a", "alice-2 b"), sent.toSet())

        accepted.clear()
        scrobbler.scrobble(song("c"), now)
        until { scrobbler.loginRefused.value }
        accepted += "bob-1"
        assertTrue(scrobbler.connect("bob-1"))
        until { !scrobbler.loginRefused.value }
        scrobbler.scrobble(song("d"), now)
        until { sent.size == 3 }
        assertEquals("bob-1 d", sent.last())
    }

    @Test fun connectingListenBrainzAgainLeavesScrobblingOff() = runBlocking<Unit> {
        val settings = settings()
        val scrobbler = ListenBrainzScrobbler(settings, scope, ListenBrainzClient(http { 200 to """{"valid":true,"user_name":"alice"}""" }))
        suspend fun scrobblesAfter(token: String): Boolean { assertTrue(scrobbler.connect(token)); return settings.listenBrainz.first().enabled }
        settings.setListenBrainzEnabled(false)
        assertTrue("a first sign-in switches it on", scrobblesAfter("one"))
        settings.setListenBrainzEnabled(false)
        listOf("one", "two").forEach { assertFalse(it, scrobblesAfter(it)) }
        scrobbler.disconnect()
        assertTrue("and so does the first after a disconnect", scrobblesAfter("two"))
    }

    @Test fun connectingLastfmAgainSendsWhatWaited() = runBlocking<Unit> {
        lateinit var scrobbler: LastfmScrobbler
        // for every listen last.fm was offered, whether the login already counted as refused
        val offered = CopyOnWriteArrayList<Boolean>()
        val sent = CopyOnWriteArrayList<String>()
        val client = http { request ->
            val form = (request.body as? FormBody)?.let { b -> (0 until b.size).associate { b.name(it) to b.value(it) } }.orEmpty()
            when (form["method"] ?: request.url.queryParameter("method")) {
                "auth.getSession" -> 200 to """{"session":{"name":"Alice","key":"new"}}"""
                "track.scrobble" -> {
                    offered += scrobbler.loginRefused.value
                    if (form["sk"] == "new") { sent += form["track"].orEmpty(); 200 to "{}" } else 403 to """{"error":9,"message":"-"}"""
                }
                else -> 200 to "{}"
            }
        }
        val settings = settings()
        settings.setLastfmKeys("key", "secret")
        settings.saveLastfm("old", "alice", "")
        scrobbler = LastfmScrobbler(settings, scope, { key, secret -> LastfmClient(key, secret, client) })
        until { scrobbler.isConnected && scrobbler.configured }
        listOf("a", "b").forEach { scrobbler.scrobble(song(it), System.currentTimeMillis()) }
        until { scrobbler.loginRefused.value }
        delay(200)

        // the page keeps its fields while other keys are typed, and nothing gets lost
        val before = offered.size
        settings.setLastfmKeys("another key", "secret")
        until { offered.size > before }
        assertTrue(offered.last())

        settings.setLastfmPendingToken("token")
        assertTrue(scrobbler.finishLink().isSuccess)
        until { sent.size == 2 && !scrobbler.loginRefused.value }
        assertEquals(setOf("a", "b"), sent.toSet())
    }
}

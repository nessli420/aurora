package com.aurora.music.diagnostics

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.remote.AuroraHttp
import com.aurora.music.util.AppLog
import com.aurora.music.util.FileLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress

class DiagnosticSourcesTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun close() { Diagnostics.recording = null; scope.cancel() }

    @Test fun requestsAreNotedWithoutTheirSecrets() = runBlocking {
        val server = MockWebServer().apply { enqueue(MockResponse().setBody("hello")); enqueue(MockResponse().setResponseCode(403)); start() }
        val recorder = DiagnosticRecorder(File(temp.root, "d"), scope)
        recorder.start(setOf(DiagnosticArea.NETWORK), false)
        for (path in listOf("/rest/ping.view?u=me&t=hush", "/private/thing?x=1"))
            AuroraHttp.base.newCall(Request.Builder().url(server.url(path)).build()).execute().use { it.body?.string() }
        recorder.stop()
        server.shutdown()
        val counts = recorder.state.value.counts
        val text = counts.recent.joinToString("\n")
        assertEquals(text, 2, counts.events)
        assertEquals("a refusal stands out", 1, counts.warnings)
        assertTrue(text, "GET http://[server]/rest/ping.view 200 in" in text && "GET http://[server]/… 403 in" in text)
        for (left in listOf("hush", "u=me", "localhost", "127.0.0.1", "private")) assertFalse("$left in $text", left in text)
    }

    @Test fun whatASignInWasAnsweredStaysReadable() = runBlocking {
        val server = MockWebServer().apply { repeat(2) { enqueue(MockResponse().setResponseCode(400)) }; start() }
        val http = AuroraHttp.base.newBuilder().dns(object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) }).build()
        val recorder = DiagnosticRecorder(File(temp.root, "d"), scope)
        recorder.start(setOf(DiagnosticArea.NETWORK), false)
        fun ask(host: String) = runCatching { http.newCall(Request.Builder().url("http://$host:${server.port}/oauth2/token").post(FormBody.Builder().add("code", "hush").build()).build()).execute().close() }
        ask("metabrainz.org")
        ask("home.example.org")
        server.shutdown()
        http.connectionPool.evictAll()
        ask("metabrainz.org")
        recorder.stop()
        val text = recorder.state.value.counts.recent.joinToString("\n")
        for (line in listOf("POST http://metabrainz.org/oauth2/token 400 in", "POST http://[server]/oauth2/token 400 in", "no connection for POST http://metabrainz.org/oauth2/token (java", "POST http://metabrainz.org/oauth2/token failed after"))
            assertTrue("$line is not in $text", line in text)
        assertFalse(text, "hush" in text)
    }

    @Test fun settingsNeverCarryALogin() = runBlocking {
        val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") }, temp.root, temp.root)
        val login = Session("https://home.example.org", "somebody", "salty-salt", "hush-token", ServerType.JELLYFIN, "user-id-1", clientToken = "client-token")
        store.saveSession(login)
        store.setGapless(false)
        val values = store.diagnosticValues.first()
        assertEquals("false", values["gapless"])
        for (left in listOf("example", "somebody", "salty", "hush", "user-id", "client-token")) assertFalse(left, values.any { left in it.key || left in it.value })
        val hidden = DiagnosticDesk.privateIn(login)
        assertEquals(setOf("home.example.org", "somebody", "user-id-1", "hush-token", "salty-salt", "client-token"), hidden.toSet())
    }

    @Test fun theMusicBrainzLoginIsLeftOutOfEveryLog() = runBlocking {
        val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") }, temp.root, temp.root)
        store.saveMusicBrainz(MusicBrainzAccount("somebody", "hush-access", "hush-refresh", 1_800_000_000_000), "own-id" to "own-secret")
        val private = listOf("somebody", "hush-access", "hush-refresh", "own-id", "own-secret")
        val values = store.diagnosticValues.first()
        for (left in private + "1800000000000") assertFalse(left, values.any { left in it.value })
        val log = FileLog(File(temp.root, "log"))
        log.write(AppLog.Level.WARN, "Test", private.joinToString(" and "), null)
        val logs = DiagnosticDesk(File(temp.root, "diagnostics"), log, scope, store) { emptyList() }.logs
        val lines = logs.read(logs.list().single())
        for (left in private) assertFalse("$left in $lines", lines.any { left in it })
    }
}

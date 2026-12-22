package com.aurora.music.data

import com.aurora.music.model.Song
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DownloadRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val session = Session("https://music.example", "listener", "", "token")
    private val identity = PlaybackSourceIdentity.fromSession(session, "")
    private val audio = ByteArray(5_000) { (it % 251).toByte() }
    private val calls = CopyOnWriteArrayList<String>()

    private class Answer(val body: ByteArray, val type: String? = "audio/flac", val code: Int = 200)

    // answers by the last part of the url instead of the network, counting from one
    private fun server(answer: (song: String, call: Int) -> Answer) = OkHttpClient.Builder().addInterceptor { chain ->
        val song = chain.request().url.pathSegments.last()
        val given = synchronized(calls) { calls += song; answer(song, calls.count { it == song }) }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(given.code).message("")
            .body(given.body.toResponseBody(given.type?.toMediaType())).build()
    }.build()

    private fun manager(dir: File, http: OkHttpClient, allowed: MutableStateFlow<Boolean?> = MutableStateFlow(true),
                        persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) = DownloadManager(dir, { it }, { null },
        streamUrlProvider = { id, _, _ -> "${session.server}/stream/$id" },
        currentServerIdProvider = { session.server },
        playbackSourceProvider = { identity },
        copyCached = { _, file, _ -> file.writeBytes(audio) },
        httpProvider = { http }, networkAllowed = { allowed }, persist = persist)

    private fun song(id: String, url: String = "https://music.example/stream/$id") = Song(id, "Song $id", "Artist", "Album", "", 100, streamUrl = url)

    private suspend fun DownloadManager.await(id: String, state: DownloadState) = withTimeout(10_000) { states.first { it[id] == state } }

    private fun waitFor(check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue(check())
    }

    @Test fun aRestartOnlyRemovesWhatWasLeftHalfDone() = runBlocking {
        val dir = folder.newFolder()
        val kept = DownloadedSong("kept", "Kept", "Artist", "", "", "", 100,
            File(dir, "server/kept.audio").apply { parentFile.mkdirs(); writeText("audio") }.absolutePath, "")
        File(dir, "index.json").writeText(Gson().toJson(listOf(kept)))
        val half = File(dir, "server/transfer_123/audio").apply { parentFile.mkdirs(); writeText("half a song") }
        val older = File(dir, "transfer_9/audio").apply { parentFile.mkdirs(); writeText("half a song") }
        val cover = File(dir, "server/cover_1.part").apply { writeText("half a cover") }
        val downloads = manager(dir, server { _, _ -> Answer(audio) })
        waitFor { listOf(half.parentFile, older.parentFile, cover).none { it.exists() } }
        assertEquals(setOf("kept"), downloads.downloads.value.keys)
        assertEquals("audio", File(downloads.get("kept")!!.audioPath).readText())
    }

    @Test fun songsWaitForAConnectionTheyMayUseWhileCopiesGoOn() = runBlocking {
        val allowed = MutableStateFlow<Boolean?>(null)
        val downloads = manager(folder.newFolder(), server { _, _ -> Answer(audio) }, allowed)
        val ids = (1..5).map { "s$it" }
        assertTrue(downloads.downloadAll(ids.map { song(it) }))
        assertTrue(downloads.downloadSong(song("cached", "aurora-cache://cached")))
        downloads.await("cached", DownloadState.Done)
        allowed.value = false
        Thread.sleep(200)
        assertTrue(calls.isEmpty())
        assertEquals(setOf(DownloadState.Queued), ids.map { downloads.states.value[it] }.toSet())
        allowed.value = true
        withTimeout(10_000) { downloads.downloads.first { it.keys.containsAll(ids) } }
        assertEquals(ids.size, calls.size)
    }

    @Test fun aSongOnTheDeviceIsCopiedWithoutAConnection() = runBlocking {
        val held = MutableStateFlow<Boolean?>(false)
        val downloads = DownloadManager(folder.newFolder(), { it }, { audio.inputStream() },
            streamUrlProvider = { id, _, _ -> if (id == "local") "content://media/local" else "https://music.example/stream/$id" },
            networkAllowed = { held })
        val local = song("local", "content://media/local")
        // a server's song with a match on the device is still fetched from the server
        val matched = song("matched", "content://media/other")
        assertFalse(downloads.needsNetwork(local))
        assertTrue(downloads.needsNetwork(matched))
        assertTrue(downloads.downloadAll(listOf(matched, local)))
        downloads.await("local", DownloadState.Done)
        assertArrayEquals(audio, File(downloads.get("local")!!.audioPath).readBytes())
        assertEquals(DownloadState.Queued, downloads.states.value["matched"])
    }

    @Test fun leavingTheAllowedConnectionPausesASongInsteadOfFailingIt() = runBlocking {
        val allowed = MutableStateFlow<Boolean?>(true)
        val downloads = manager(folder.newFolder(), server { _, call ->
            if (call == 1) { allowed.value = false; throw IOException("unexpected end of stream") }
            Answer(audio)
        }, allowed)
        assertTrue(downloads.downloadSong(song("a")))
        waitFor { calls.size == 1 }
        downloads.await("a", DownloadState.Queued)
        Thread.sleep(200)
        assertEquals(1, calls.size)
        allowed.value = true
        downloads.await("a", DownloadState.Done)
        assertEquals(2, calls.size)
    }

    @Test fun aConnectionLeftDuringTheLookupIsNotUsedForTheSong() = runBlocking {
        val allowed = MutableStateFlow<Boolean?>(true)
        val http = server { _, _ -> Answer(audio) }
        val lookups = AtomicInteger()
        val downloads = DownloadManager(folder.newFolder(), { it }, { null }, httpProvider = { http }, networkAllowed = { allowed },
            downloadUrlResolverProvider = { { id, _, _ -> if (lookups.incrementAndGet() == 1) allowed.value = false; "https://music.example/stream/$id" } })
        assertTrue(downloads.downloadSong(song("a")))
        waitFor { lookups.get() == 1 }
        downloads.await("a", DownloadState.Queued)
        Thread.sleep(200)
        assertTrue(calls.isEmpty())
        allowed.value = true
        downloads.await("a", DownloadState.Done)
        assertEquals(listOf("a"), calls)
    }

    @Test fun anErrorPageIsNeverSavedAsASong() = runBlocking {
        val pages = mapOf(
            "xml" to Answer("""<subsonic-response status="failed"/>""".toByteArray(), "text/xml"),
            "json" to Answer("""{"error":"no license"}""".toByteArray(), "application/json; charset=utf-8"),
            "html" to Answer("<html>Sign in</html>".toByteArray(), "text/html"),
            "untyped" to Answer("\r\n<!DOCTYPE html>".toByteArray(), null),
        )
        val songs = mapOf("flac" to Answer(audio), "binary" to Answer(audio, "application/octet-stream"),
            "text" to Answer(audio, "text/plain"), "mislabelled" to Answer(audio, "text/html; charset=UTF-8"), "nothing" to Answer(audio, null))
        val downloads = manager(folder.newFolder(), server { song, _ -> pages[song] ?: songs.getValue(song) })
        for (id in pages.keys) {
            assertTrue(downloads.downloadSong(song(id)))
            downloads.await(id, DownloadState.Failed)
            assertNull(downloads.get(id))
        }
        assertEquals("a page stays a page", pages.size, calls.size)
        for (id in songs.keys) {
            assertTrue(downloads.downloadSong(song(id)))
            downloads.await(id, DownloadState.Done)
            assertArrayEquals(audio, File(downloads.get(id)!!.audioPath).readBytes())
        }
    }

    @Test fun aLongListSharesItsIndexWrites() = runBlocking {
        val writes = CopyOnWriteArrayList<Int>()
        val dir = folder.newFolder()
        val downloads = manager(dir, server { _, _ -> Answer(audio) }, persist = { file, bytes ->
            if (file.name == "index.json") writes += JsonParser.parseString(bytes.decodeToString()).asJsonArray.size()
            persistBackupFileAtomically(file, bytes)
        })
        val songs = (1..40).map { song("s$it") }
        assertTrue(downloads.downloadCollection("p", "playlist", "P", "", "", songs))
        withTimeout(10_000) { downloads.downloads.first { it.size == songs.size } }
        waitFor { writes.lastOrNull() == songs.size }
        assertTrue("${writes.size} writes for ${songs.size} songs", writes.size <= 3)
        withTimeout(10_000) { while (manager(dir, server { _, _ -> Answer(audio) }).downloads.value.size != songs.size) Thread.sleep(50) }
    }
}

package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.coroutines.EmptyCoroutineContext

private fun unsupported(): MediaBackend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
    throw UnsupportedOperationException(method.name)
} as MediaBackend

class LikesCheckTest {
    private class Source(name: String = "one") : MediaBackend by unsupported() {
        override val session = Session("https://$name.invalid", name, "salt", "token", ServerType.SUBSONIC, "user-$name")
        override val signedIn = true
        @Volatile var asked = 0
        @Volatile var gate: CompletableDeferred<Unit>? = null
        @Volatile var down = false
        override suspend fun starredIds() = emptySet<String>()
        @Volatile var starred = emptyList<Song>()
        override suspend fun starredSongs() = starred
        override suspend fun likedSongIds(ids: List<String>): Set<String> {
            asked++
            gate?.await()
            if (down) throw java.io.IOException("down")
            return ids.filterTo(HashSet()) { it == "b" }
        }
    }

    private fun song(id: String) = Song(id, "Title $id", "Artist", "Album", "", 200)

    private val dir: File = Files.createTempDirectory("aurora-likes-check").toFile()
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val source = Source()
    private val likes = Likes(scope, MusicRepository({ source }, DownloadManager(dir, { "file://$it" }, { null }), mapping = EmptyCoroutineContext)) { _, _ -> }

    @After fun tearDown() {
        scope.cancel()
        executor.shutdownNow()
        dir.deleteRecursively()
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(5_000) { while (!condition()) delay(5) }

    @Test fun aListIsAskedAboutOnceUntilTheAccountChanges() = runBlocking(dispatcher) {
        val songs = listOf(song("a"), song("b"))
        likes.checkList(songs)
        until { "b" in likes.likedIds.value }
        likes.checkList(songs)
        likes.checkList(songs.toList())
        delay(50)
        assertEquals(1, source.asked)
        likes.reset()
        likes.checkList(songs)
        until { source.asked == 2 }
    }

    @Test fun aListIsAskedAboutAgainAfterAFailure() = runBlocking(dispatcher) {
        val errors = mutableListOf<String>()
        val reporting = ReportingMediaBackend(source, errors::add)
        val likes = Likes(scope, MusicRepository({ reporting }, DownloadManager(dir, { "file://$it" }, { null }), mapping = EmptyCoroutineContext)) { _, _ -> }
        val songs = listOf(song("a"), song("b"))
        source.down = true
        likes.checkList(songs)
        until { errors.size == 1 }
        delay(50)
        source.down = false
        likes.checkList(songs)
        until { "b" in likes.likedIds.value }
    }

    @Test fun theSongsOfAStationAskTogether() = runBlocking(dispatcher) {
        val songs = (0..50).map { song("s$it") } + song("b")
        suspend fun plays(index: Int, queue: List<Song>) { likes.checkPlaying(queue[index], queue, index); delay(5) }
        plays(0, songs.take(1))
        until { source.asked == 1 }
        plays(1, songs)
        until { "b" in likes.likedIds.value }
        for (index in 2 until songs.size) plays(index, songs)
        delay(50)
        assertEquals(2, source.asked)
    }

    @Test fun anAnswerFromBeforeAnAccountChangeIsDropped() = runBlocking(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        source.gate = gate
        likes.checkList(listOf(song("a"), song("b")))
        until { source.asked == 1 }
        likes.reset()
        gate.complete(Unit)
        delay(50)
        assertFalse("b" in likes.likedIds.value)
    }

    @Test fun theFirstSongsOfAVeryLongListShowALikeFromAnotherAccount() = runBlocking(dispatcher) {
        val songs = (0 until 6_000).map { song("s$it") }
        // the other account's copy has its own id
        val other = Source("two").apply { starred = listOf(song("other").copy(title = songs[0].title), song("last").copy(title = songs.last().title)) }
        val repository = MusicRepository({ source }, DownloadManager(dir, { "file://$it" }, { null }), likeSourcesProvider = { listOf(source, other) }, mapping = EmptyCoroutineContext)
        val likes = Likes(scope, repository) { _, _ -> }
        likes.refresh()
        likes.checkList(songs)
        likes.checkVisible(likeWindow(songs, 0))
        until { "s0" in likes.likedIds.value }
        assertFalse("s5999" in likes.likedIds.value)
        likes.checkVisible(likeWindow(songs, 119))
        until { "s5999" in likes.likedIds.value }
    }

    @Test fun theWindowCoversItsBucketWithAMarginEachWay() {
        val songs = (0 until 230).map { song("s$it") }
        assertEquals((0 until 150).map { "s$it" }, likeWindow(songs, 0).map { it.id })
        assertEquals((50 until 230).map { "s$it" }, likeWindow(songs, 2).map { it.id })
        assertTrue(likeWindow(songs, 9).isEmpty())
    }
}

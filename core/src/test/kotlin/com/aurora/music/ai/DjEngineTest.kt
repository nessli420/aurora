package com.aurora.music.ai

import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.HomeData
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.SearchResults
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.data.Lyrics
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.random.Random

class DjEngineTest {
    private fun song(id: String, artist: String, genre: String) = Song(id, "Track $id", artist, "Album $id", "", 210, genre = genre, albumId = "al$id")

    private val library = (1..30).map { song("lib$it", "Artist ${it % 10}", if (it % 3 == 0) "Ambient" else if (it % 3 == 1) "Rock" else "Pop") }
    private val catalogue = (1..10).map { song("cat$it", "Portishead", "Trip Hop") }

    private inner class Source(
        val songs: List<Song> = library,
        val starred: List<Song> = songs.take(2),
        val related: (String) -> List<Song> = { emptyList() },
        val all: suspend () -> List<Song> = { songs },
    ) : MediaBackend {
        override val session = Session("https://dj.invalid", "dj", "salt", "token", ServerType.SUBSONIC, "user")
        override suspend fun ping() = true
        override suspend fun home() = HomeData()
        override suspend fun allAlbums() = emptyList<Album>()
        override suspend fun allArtists() = emptyList<Artist>()
        override suspend fun allPlaylists() = emptyList<Playlist>()
        override suspend fun allSongs() = all()
        override suspend fun starredSongs() = starred
        override suspend fun starredCount() = 2
        override suspend fun starredIds() = library.take(2).map { it.id }.toSet()
        override suspend fun songFor(id: String) = (library + catalogue).firstOrNull { it.id == id }
        override suspend fun search(query: String) = SearchResults(songs = catalogue.filter { query.contains("portishead", ignoreCase = true) })
        override suspend fun scrobble(id: String) = Unit
        override suspend fun radio(seedId: String) = related(seedId)
        override suspend fun createPlaylist(name: String) = false
        override suspend fun updatePlaylist(id: String, name: String?, comment: String?) = false
        override suspend fun deletePlaylist(id: String) = false
        override suspend fun setStarred(id: String, starred: Boolean, kind: String) = false
        override suspend fun detail(kind: String, id: String): DetailData? = null
        override suspend fun serverLyrics(song: Song): Lyrics? = null
        override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean) = ""
        override fun coverArtUrl(id: String, size: Int) = ""
    }

    private val dir = Files.createTempDirectory("aurora-dj").toFile()
    private val source = Source()
    private val engine = DjEngine(MusicRepository({ source }, DownloadManager(dir, { "file://$it" }, { null })), PlayHistoryStore(dir), null, { false })

    @Test fun picksOnlyRealTracksFromTheLibraryAndSearch() = runBlocking {
        val read = engine.interpret("calm ambient like portishead, no rock")
        assertFalse(read.usedModel)
        val picked = engine.pick(read.intent, 12)
        val known = (library + catalogue).map { it.id }.toSet()
        assertTrue(picked.isNotEmpty())
        assertTrue(picked.all { it.id in known })
        assertTrue(picked.none { it.genre == "Rock" })
        assertTrue(picked.any { it.artist == "Portishead" })
        assertTrue("Ambient" in engine.vocabulary().genres)
    }

    @Test fun aSongAlreadyHeardIsNotPickedUnderAnotherId() = runBlocking {
        val picked = engine.pick(DjIntent(), 30, heard = { it.artist == "Artist 1" })
        assertTrue(picked.isNotEmpty())
        assertTrue(picked.none { it.artist == "Artist 1" })
    }

    @Test fun aSourceThatGivesUpOnItsOwnDoesNotEndTheRequest() = runBlocking {
        val slow = Source(all = { withTimeout(50) { awaitCancellation() } })
        withTimeout(30_000) { engineFor { slow }.pick(DjIntent(), 5) }
        Unit
    }

    @Test fun aSourceChangeIsSeenOnceTheLibraryIsForgotten() = runBlocking {
        var current: MediaBackend = source
        val dj = DjEngine(MusicRepository({ current }, DownloadManager(dir, { "file://$it" }, { null })), PlayHistoryStore(dir), null, { false })
        assertTrue("Ambient" in dj.vocabulary().genres)
        current = Source(emptyList())
        assertTrue("Ambient" in dj.vocabulary().genres)
        dj.forgetLibrary()
        assertTrue(dj.vocabulary().genres.isEmpty())
    }

    @Test fun likesGoWithTheAccountTheyBelongTo() = runBlocking {
        var current = Source(emptyList(), starred = catalogue.take(2))
        val dj = engineFor { current }
        withTimeout(10_000) { while (dj.pick(DjIntent(), 5).size < 2) delay(20) }
        current = Source(emptyList())
        dj.forgetLibrary()
        assertTrue(dj.pick(DjIntent(), 5).isEmpty())
    }

    @Test fun aLibraryStillLoadingWhenItIsForgottenIsNotKept() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<List<Song>>()
        var current = Source(all = { asked.complete(Unit); answer.await() })
        val dj = engineFor { current }
        val loading = async(Dispatchers.Default) { dj.vocabulary() }
        asked.await()
        current = Source(emptyList())
        dj.forgetLibrary()
        answer.complete(library)
        loading.await()
        assertTrue(dj.vocabulary().genres.isEmpty())
    }

    private val history = PlayHistoryStore(dir)
    private val auto = engineFor { source }

    private fun engineFor(backend: () -> MediaBackend) = DjEngine(MusicRepository(backend, DownloadManager(dir, { "file://$it" }, { null })), history, null, { false })

    private class FakeQueue : DjMode.Queue {
        val items = mutableListOf<Song>()
        var index = 0
        override val current get() = items.getOrNull(index)
        var looks = 0
        override val upcoming get() = items.drop(index + 1).also { looks++ }
        override fun append(songs: List<Song>) { items += songs }
        override fun playInstead(songs: List<Song>) { while (items.size > index + 1) items.removeAt(items.size - 1); items += songs; index++ }
        override var playing = true
        override fun pause() { playing = false }
        override fun play() { playing = true }
        override fun dropLines() { items.subList(index + 1, items.size).removeAll { it.isDjSpeech() } }
    }

    private suspend fun DjMode.settle() = withTimeout(10_000) { do delay(20) while (state.value.busy) }

    @Test fun djDecidesFromHistoryWithoutAPrompt() = runBlocking {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        (3 downTo 1).forEach { n -> (1..6).forEach { i -> history.record(library[i], now - n * day + i * 60_000) } }
        val session = DjSession(listOf(DjSegment.REPEAT))
        val set = auto.nextSet(session, null)!!
        assertEquals(DjSegment.REPEAT, set.segment)
        assertEquals((1..6).map { library[it].id }.toSet(), set.songs.map { it.id }.toSet())
        val mix = auto.nextSet(session, null)!!
        assertEquals(DjSegment.MIX, mix.segment)
        assertTrue(mix.songs.none { it.id in set.songs.map { s -> s.id } })
    }

    @Test fun importedPlaysTakeNoPlaceFromSongsThatCanPlay() = runBlocking {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val imported = (1..200).map { song("imported:$it", "Elsewhere $it", "Pop") }
        (2 downTo 1).forEach { n -> (imported + library.take(6)).forEachIndexed { i, s -> history.record(s, now - n * day + i * 60_000) } }
        val set = auto.nextSet(DjSession(listOf(DjSegment.REPEAT)), null, random = Random(1))!!
        assertEquals(DjSegment.REPEAT, set.segment)
        assertEquals(library.take(6).map { it.id }.toSet(), set.songs.map { it.id }.toSet())

        val seeds = java.util.Collections.synchronizedList(ArrayList<String>())
        val fresh = engineFor { Source(related = { seeds += it; catalogue }) }.nextSet(DjSession(listOf(DjSegment.NEW)), null, random = Random(1))!!
        assertEquals(DjSegment.NEW, fresh.segment)
        assertTrue(fresh.songs.all { s -> catalogue.any { it.id == s.id } })
        assertEquals(3, seeds.size)
    }

    @Test fun aSongThatIsAlwaysSkippedIsNoFavouriteAndNotNewEither() = runBlocking {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val rock = library.filter { it.genre == "Rock" }.take(6)
        val (played, new) = rock.takeLast(2)
        for (n in 8 downTo 1) {
            rock.take(4).forEachIndexed { i, s -> history.recordListening(s, 2_000, now - n * day + i * 60_000) }
            if (n <= 3) history.recordListening(played, 210_000, now - n * day + 600_000)
        }
        val dj = engineFor { Source(rock, starred = emptyList()) }
        assertEquals(played.id, dj.pick(DjIntent(familiarity = DjFamiliarity.FAVOURITES), 1).single().id)
        assertEquals(new.id, dj.pick(DjIntent(familiarity = DjFamiliarity.DISCOVER), 1).single().id)
    }

    @Test fun aSmallLibraryComesRoundAgain() = runBlocking {
        val dj = engineFor { Source(library.take(12)) }
        val session = dj.newSession(Random(1))
        var last = emptyList<Song>()
        repeat(8) { round ->
            val set = dj.nextSet(session, last.lastOrNull(), random = Random(round))
            assertTrue("set $round", set != null)
            assertTrue("what just played stays away", set!!.songs.none { it in last.takeLast(3) })
            last = set.songs
        }
    }

    @Test fun aSmallLibraryHeardThisMorningCanStillStartTheDj() = runBlocking {
        val now = System.currentTimeMillis()
        val small = library.take(12)
        small.forEachIndexed { i, s -> history.record(s, now - (3 * 60 - i * 10) * 60_000L) }
        val set = engineFor { Source(small) }.nextSet(DjSession(), null)!!
        assertTrue(set.songs.none { it in small.takeLast(3) })
    }

    @Test fun aSteeredDjGoesOnWhenItsSongsRunOut() = runBlocking {
        val dj = DjMode(engineFor { Source(library.take(12)) }, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        val queue = FakeQueue()
        started(dj, queue)
        for (wish in listOf("rock", "ambient")) {
            val before = queue.index
            dj.steer(wish, queue)
            dj.settle()
            assertFalse(wish, dj.state.value.failed)
            assertEquals(before + 1, queue.index)
            repeat(4) {
                queue.index = queue.items.size - 1
                dj.onQueueChanged(queue)
                dj.settle()
                assertFalse("$wish $it", dj.state.value.failed)
                assertTrue(queue.upcoming.size >= 4)
            }
        }
        dj.stop()
    }

    @Test fun djModeStartsRefillsSwitchesAndSteers() = runBlocking {
        // more ambient songs than the first two sets can use up
        val songs = library + (31..50).map { song("lib$it", "Artist ${it % 10}", "Ambient") }
        val dj = DjMode(engineFor { Source(songs) }, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        val queue = FakeQueue()
        var started: Boolean? = null
        dj.start(queue, { queue.items += it }, { started = it })
        withTimeout(10_000) { while (started == null) delay(20) }
        assertEquals(true, started)
        assertEquals(DjMode.BATCH, queue.items.size)
        queue.index = queue.items.size - 2
        dj.onQueueChanged(queue)
        dj.settle()
        assertEquals(DjMode.BATCH * 2, queue.items.size)
        assertEquals(queue.items.size, queue.items.map { it.id }.toSet().size)
        dj.steer("switch to ambient", queue)
        withTimeout(10_000) { while (dj.state.value.intent?.genres?.firstOrNull() != "Ambient" || dj.state.value.busy) delay(20) }
        assertTrue((listOf(queue.current!!) + queue.upcoming).all { it.genre == "Ambient" })
        val before = queue.index
        dj.switchUp(queue)
        dj.settle()
        assertEquals(before + 1, queue.index)
        queue.items.clear(); queue.index = 0; queue.items += song("other", "Someone", "Jazz")
        dj.onQueueChanged(queue)
        assertFalse(dj.state.value.active)
    }

    @Test fun sessionsDoNotRepeatEachOtherOrOpenTheSameWay() = runBlocking {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        (3 downTo 1).forEach { n -> library.forEachIndexed { i, s -> history.record(s, now - n * day + i * 60_000) } }
        val first = auto.nextSet(auto.newSession(Random(1)), null, random = Random(1))!!
        val second = auto.nextSet(auto.newSession(Random(2)), null, random = Random(2))!!
        assertTrue(first.songs.map { it.id }.intersect(second.songs.map { it.id }.toSet()).isEmpty())
        val openers = (0 until 40).map { seed ->
            val engine = DjEngine(MusicRepository({ source }, DownloadManager(dir, { "file://$it" }, { null })), history, null, { false })
            engine.nextSet(engine.newSession(Random(seed)), null, random = Random(seed))!!.segment
        }.toSet()
        assertTrue("openers $openers", openers.size >= 2)
    }

    @Test fun theOldQueueReportingDuringStartDoesNotEndTheSession() = runBlocking {
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        val queue = FakeQueue().apply { items += song("old", "Someone", "Jazz") }
        val waiting = mutableListOf<Song>()
        var started: Boolean? = null
        dj.start(queue, { waiting += it }, { started = it })
        withTimeout(10_000) { while (started == null) delay(20) }
        dj.onQueueChanged(queue)
        assertTrue(dj.state.value.active)
        queue.items.clear(); queue.items += waiting
        dj.onQueueChanged(queue)
        assertEquals(waiting.first(), dj.known(waiting.first().id))
        queue.items.clear(); queue.items += song("other", "Someone", "Jazz")
        dj.onQueueChanged(queue)
        assertFalse(dj.state.value.active)
    }

    @Test fun aStartThePlayerNeverTookEndsTheSession() = runBlocking {
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), startGraceMs = 50)
        var started: Boolean? = null
        dj.start(FakeQueue(), {}, { started = it })
        withTimeout(10_000) { while (started == null) delay(20) }
        withTimeout(5_000) { while (dj.state.value.active) delay(10) }
    }

    @Test fun anEmptiedQueueEndsTheSession() = runBlocking {
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        val queue = FakeQueue()
        started(dj, queue)
        dj.onQueueChanged(queue)
        queue.items.clear()
        dj.onQueueChanged(queue)
        assertFalse(dj.state.value.active)
    }

    @Test fun aFailedRefillTriesAgainWithoutATrackChange() = runBlocking {
        // too few songs for a second set
        val dj = DjMode(engineFor { Source(library.take(4)) }, CoroutineScope(SupervisorJob() + Dispatchers.Default), retryMs = 30)
        val queue = FakeQueue()
        started(dj, queue)
        var tries = 0
        while (!dj.state.value.failed && tries++ < 12) {
            queue.index = queue.items.size - 1
            dj.onQueueChanged(queue)
            dj.settle()
        }
        assertTrue(dj.state.value.failed)
        val before = queue.looks
        withTimeout(5_000) { while (queue.looks <= before) delay(10) }
        dj.stop()
    }

    @Test fun refillWaitsUntilTheLineHasPlayed() = runBlocking {
        val voice = FakeVoice()
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), voice)
        val queue = FakeQueue()
        started(dj, queue)
        queue.items.subList(3, queue.items.size).clear()
        dj.onQueueChanged(queue)
        assertFalse(dj.state.value.busy)
        queue.index = 1
        dj.onQueueChanged(queue)
        dj.settle()
        assertTrue(queue.items.size > 3)
        assertTrue(voice.moments.last() is DjMoment.NextSet)
    }

    private class FakeVoice : DjVoice {
        val moments = mutableListOf<DjMoment>()
        override fun script(moment: DjMoment): DjScript { moments += moment; return DjScript("line ${moments.size}", "AI DJ", "label") }
        override suspend fun synthesize(text: String, id: String) = DjAudio("file:///$id.wav", 3)
        override fun clear(keep: String?) {}
    }

    private class FakeEars(val heard: String) : DjEars {
        var open = false
        override fun start(): Boolean { open = true; return true }
        override suspend fun stop(): String { open = false; return heard }
    }

    @Test fun djSpeaksBeforeEachSetAndTheScreenFollows() = runBlocking {
        val voice = FakeVoice()
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), voice)
        val queue = FakeQueue()
        var started: Boolean? = null
        dj.start(queue, { queue.items += it }, { started = it })
        withTimeout(10_000) { while (started == null) delay(20) }
        assertTrue(queue.items.first().isDjSpeech())
        assertTrue(voice.moments.single() is DjMoment.Welcome)
        assertEquals(DjMode.BATCH + 1, queue.items.size)
        dj.onQueueChanged(queue)
        assertEquals("line 1", dj.state.value.speech?.text)
        queue.index = 1
        dj.onQueueChanged(queue)
        assertEquals(null, dj.state.value.speech)
        dj.switchUp(queue)
        dj.settle()
        assertTrue(queue.current!!.isDjSpeech())
        assertTrue(voice.moments.last() is DjMoment.Switch)
        assertFalse(queue.upcoming.any { it.isDjSpeech() })
    }

    private suspend fun started(dj: DjMode, queue: FakeQueue) {
        var ok: Boolean? = null
        // as the players do it: the set replaces the queue, and the change is reported
        dj.start(queue, { dj.replacedBy(it); queue.items += it }, { ok = it })
        withTimeout(10_000) { while (ok == null) delay(20) }
        assertTrue(dj.state.value.active)
        dj.onQueueChanged(queue)
    }

    @Test fun otherMusicEndsTheDjEvenWithASongItPlaced() = runBlocking {
        var songs = CompletableDeferred(library)
        val engine = engineFor { Source(all = { songs.await() }) }
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeVoice())
        val queue = FakeQueue()
        started(dj, queue)
        dj.replacedBy(library.take(2) + queue.items[1])
        assertFalse(dj.state.value.active)
        // and while its first set is still being picked, that set stays away
        songs = CompletableDeferred()
        engine.forgetLibrary()
        var played: List<Song>? = null
        dj.start(queue, { played = it }, {})
        dj.replacedBy(library.take(1))
        songs.complete(library)
        delay(500)
        assertFalse(dj.state.value.active)
        assertEquals(null, played)
    }

    @Test fun stoppingTakesTheLinesStillToComeAlong() = runBlocking {
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeVoice())
        val queue = FakeQueue()
        started(dj, queue)
        queue.index = queue.items.size - 2
        dj.onQueueChanged(queue)
        dj.settle()
        assertTrue(queue.upcoming.any { it.isDjSpeech() })
        val songs = queue.upcoming.filterNot { it.isDjSpeech() }
        dj.stop()
        assertEquals(songs, queue.upcoming)
        assertTrue(queue.playing)
    }

    @Test fun stoppingWhileARequestIsWorkedOutLetsTheMusicGoOn() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val ears = object : DjEars {
            override fun start() = true
            override suspend fun stop(): String { asked.complete(Unit); awaitCancellation() }
        }
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeVoice(), ears)
        val queue = FakeQueue()
        started(dj, queue)
        assertTrue(dj.startListening(queue))
        dj.stopListening(queue)
        withTimeout(10_000) { asked.await() }
        assertFalse(queue.playing)
        dj.stop()
        assertTrue(queue.playing)
    }

    @Test fun aHoldBeforeTheFirstSetChangesNothing() = runBlocking {
        val ears = FakeEars("play some portishead")
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeVoice(), ears)
        val queue = FakeQueue()
        var ok: Boolean? = null
        dj.start(queue, { queue.items += it }, { ok = it })
        assertTrue(dj.startListening(queue))
        assertFalse(ears.open || dj.state.value.listening)
        dj.stopListening(queue)
        withTimeout(10_000) { while (ok == null) delay(20) }
        assertEquals(true, ok)
    }

    @Test fun aPauseWhileTheNextSetIsPickedStays() = runBlocking {
        val voice = FakeVoice()
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), voice)
        val queue = FakeQueue()
        started(dj, queue)
        dj.switchUp(queue)
        queue.pause()
        dj.settle()
        assertTrue(voice.moments.last() is DjMoment.Switch)
        assertFalse(queue.playing)
        // asked for with the music paused, it starts
        dj.switchUp(queue)
        dj.settle()
        assertTrue(queue.playing)
    }

    @Test fun onlyTheWholePhraseSwitches() {
        listOf("next", "skip", "next song please", "skip this one", "play something else", "ok switch it up now").forEach { assertTrue(it, DjMode.asksToSwitch(it)) }
        listOf("play radiohead next", "skip the slow songs", "something else by radiohead", "").forEach { assertFalse(it, DjMode.asksToSwitch(it)) }
    }

    @Test fun holdingPausesMusicAndAVoiceRequestSteers() = runBlocking {
        val voice = FakeVoice()
        val ears = FakeEars("play some portishead")
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), voice, ears)
        val queue = FakeQueue()
        started(dj, queue)
        assertTrue(dj.startListening(queue))
        assertTrue(ears.open && dj.state.value.listening)
        assertFalse(queue.playing)
        dj.stopListening(queue)
        dj.settle()
        assertTrue(queue.playing)
        assertTrue(voice.moments.last() is DjMoment.Steered)
        assertTrue(queue.current!!.isDjSpeech())
        assertTrue(queue.upcoming.first().artist == "Portishead")
    }

    @Test fun holdingAgainWhileTheFirstRequestIsWorkedOutBringsTheMusicBack() = runBlocking {
        val thinking = CompletableDeferred<Unit>()
        var stops = 0
        val ears = object : DjEars {
            override fun start() = true
            override suspend fun stop(): String {
                if (stops++ == 0) { thinking.complete(Unit); awaitCancellation() }
                return ""
            }
        }
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeVoice(), ears)
        val queue = FakeQueue()
        started(dj, queue)
        dj.startListening(queue)
        dj.stopListening(queue)
        withTimeout(10_000) { thinking.await() }
        assertFalse(queue.playing)
        dj.startListening(queue)
        dj.stopListening(queue)
        dj.settle()
        assertTrue(dj.state.value.missed)
        assertTrue(queue.playing)

        // paused by the listener, so it stays that way
        queue.playing = false
        dj.startListening(queue)
        dj.stopListening(queue)
        dj.settle()
        assertFalse(queue.playing)
    }

    @Test fun aRequestThatWasReplacedDoesNotPlayWhileTheMicrophoneIsOpen() = runBlocking {
        val heard = CompletableDeferred<String>()
        val ears = object : DjEars {
            override fun start() = true
            override suspend fun stop() = heard.await()
        }
        val voice = FakeVoice()
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), voice, ears)
        val queue = FakeQueue()
        started(dj, queue)
        val songs = queue.items.toList()
        dj.startListening(queue)
        dj.stopListening(queue)
        assertTrue(dj.startListening(queue))
        heard.complete("play some portishead")
        delay(500)
        assertTrue(dj.state.value.listening)
        assertFalse(queue.playing || dj.state.value.thinking)
        assertEquals(songs, queue.items.toList())
        dj.stopListening(queue)
        dj.settle()
        assertTrue(queue.playing)
        assertEquals(1, voice.moments.count { it is DjMoment.Steered })
    }

    @Test fun switchWordsSwitchAndSilenceJustResumes() = runBlocking {
        val voice = FakeVoice()
        val dj = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), voice, FakeEars("Switch it up."))
        val queue = FakeQueue()
        started(dj, queue)
        dj.startListening(queue)
        dj.stopListening(queue)
        dj.settle()
        assertTrue(voice.moments.last() is DjMoment.Switch)
        val quiet = DjMode(engine, CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeVoice(), FakeEars(""))
        val other = FakeQueue()
        started(quiet, other)
        val before = other.items.size
        quiet.startListening(other)
        quiet.stopListening(other)
        quiet.settle()
        assertTrue(quiet.state.value.missed)
        assertTrue(other.playing)
        assertEquals(before, other.items.size)
    }

    @Test fun djWithNothingToPlayStaysOff() = runBlocking {
        val empty = Source(emptyList())
        val none = DjEngine(MusicRepository({ empty }, DownloadManager(dir, { "file://$it" }, { null })), PlayHistoryStore(Files.createTempDirectory("aurora-dj-none").toFile()), null, { false })
        val dj = DjMode(none, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        var started: Boolean? = null
        dj.start(FakeQueue(), {}, { started = it })
        withTimeout(10_000) { while (started == null) delay(20) }
        assertEquals(false, started)
        assertFalse(dj.state.value.active)
    }

    @Test fun transcriptDropsRepeatsNoiseAndFiller() {
        assertEquals("Switch it up", cleanTranscript(" Switch it up. Switch it up."))
        assertEquals("Play some 90s hip hop", cleanTranscript(" [MUSIC] Play some 90s hip hop. "))
        assertEquals("", cleanTranscript(" You"))
        assertEquals("", cleanTranscript(" Thank you."))
        assertEquals("Something for you", cleanTranscript("Something for you"))
        assertEquals("Slow it down a bit", cleanTranscript(" Slow it down a bit. Slow"))
        assertEquals("Play some hip hop", cleanTranscript("Play some hip hop Play some hip hop Play"))
        assertEquals("hip hop and more hip hop", cleanTranscript("hip hop and more hip hop"))
    }
}

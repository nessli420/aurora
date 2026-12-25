package com.aurora.music.data.copying

import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.FollowedArtist
import com.aurora.music.data.HiddenSong
import com.aurora.music.data.IMPORTED_SONG_PREFIX
import com.aurora.music.data.LocalFile
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MatchChoice
import com.aurora.music.data.Pin
import com.aurora.music.data.PlayContext
import com.aurora.music.data.PlayedTrack
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.ServerType
import com.aurora.music.data.SmartPlaylist
import com.aurora.music.data.SmartRule
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyMergeTest {
    private val open = ArrayList<CopyDevice>()
    private fun device(name: String, vararg songs: Song) = CopyDevice(name, songs.toList()).also { open += it }
    @After fun clean() = open.forEach { it.close() }

    private val now = 1_760_000_000_000L
    private fun measured(id: String, songId: String, title: String, at: Long) = DetailedPlay(id, at, at + 180_000, 180_000,
        PlayedTrack(songId, title, "Band", "Album", "al", "ar", 200), PlayContext(output = "Speaker", zone = "Europe/Amsterdam", latitude = 52.1, longitude = 4.9, locationAccuracyM = 8f))

    // a phone with a bit of everything on it
    private suspend fun phone(): CopyDevice = device("phone", song("11", "One"), song("12", "Two"), song("13", "Only here")).apply {
        val id = local.createPlaylist("Road")
        local.addTracks(id, listOf("11", "13", "s1${MERGE_NAMESPACE_SEP}9"), listOf(SavedTrack("s1${MERGE_NAMESPACE_SEP}9", "Lent", "Other", streamUrl = "aurora-yt://k?q=lent")))
        local.setLiked("12", true)
        local.setLiked("13", true)
        history.restore(listOf(play("12", "Two", now + 9_000_000), play("55", "Server song", now + 5_000_000, "Other"), play("11", "One", now)))
        details.add(listOf(measured("live-0001", "11", "One", now)))
        guests.add(ServerType.YOUTUBE_MUSIC, Song("vid1", "Clip", "Tuber", "", "https://i.example/a.jpg", 100))
        guests.setCollectionLiked(ServerType.YOUTUBE_MUSIC, "album", "MPRE1", true)
        guests.createPlaylist(ServerType.SOUNDCLOUD, "Clouds", listOf(Song("sc1", "Cloud", "C", "", "", 90)))
        choices.setMatch("key", MatchChoice("video", "T", "A", 10))
        choices.setHidden("playlist", id, "11", true)
        settingsStore.saveSmartPlaylist(SmartPlaylist("smart-1", "Fresh", rules = listOf(SmartRule("title", "contains", "a"))))
        settingsStore.setSongHidden(HiddenSong("13", "Only here", "Band", "Album", 200), true)
        settingsStore.setArtistBlocked("Loud", true)
        settingsStore.setArtistFollowed(FollowedArtist("s1", "SPOTIFY", false, "a1", "Followed"), true)
        settingsStore.setPlaylistLiked("pl-9", true)
        settingsStore.togglePin(Pin("x", "album", "Pinned", serverId = "https://music.example"))
        settingsStore.saveProcessingPreset("Warm").getOrThrow()
    }

    private fun computer() = device("computer", song("local-aa", "One", path = "D:\\Music\\Band\\Album\\One.flac"), song("local-bb", "Two", seconds = 202), song("11", "Something else"))

    @Test fun everythingArrivesAndPointsAtTheFilesHere() = runBlocking {
        val phone = phone()
        val computer = computer()
        val result = computer.take(phone)
        assertEquals(mapOf(CopyPart.PLAYLISTS to 3, CopyPart.LIKES to 6, CopyPart.HISTORY to 3, CopyPart.DETAILS to 1, CopyPart.HIDDEN to 3, CopyPart.MATCHES to 1,
            CopyPart.PRESETS to 1, CopyPart.PINS to 1), result.added)
        val road = computer.local.playlists().single()
        assertEquals("Road", road.title)
        assertEquals("local-aa", road.trackIds!![0])
        assertTrue(road.trackIds!![1].startsWith("local-missing-"))
        assertEquals("s1${MERGE_NAMESPACE_SEP}9", road.trackIds!![2])
        assertEquals("Lent", road.foreign!!.single().title)
        assertEquals(listOf(UnmatchedSong("Only here", "Band")), result.unmatched)
        assertEquals(1, result.unmatchedCount)
        assertTrue("local-bb" in computer.local.likedIds())
        val history = computer.history.snapshot()
        assertEquals(listOf("local-bb", "55", "local-aa"), history.map { it.songId })
        assertEquals("local-album-Album", history.last().albumId)
        assertEquals(listOf(phone.guests.of(ServerType.YOUTUBE_MUSIC).single().id), computer.guests.of(ServerType.YOUTUBE_MUSIC).map { it.id })
        assertEquals(setOf("local-aa"), computer.choices.hiddenIn("playlist", road.id))
        val details = computer.details.plays(0, Long.MAX_VALUE)
        assertEquals("local-aa", details.single { !it.imported }.track.songId)
        // the play that was measured isn't there a second time as a play from the history
        assertEquals(3, details.size)
        assertEquals(1, computer.changes)
    }

    @Test fun previewSaysTheSameAndChangesNothing() = runBlocking {
        val phone = phone()
        val computer = computer()
        val before = computer.everything()
        val copy = CopyReader.read(phone.file())
        val preview = computer.stores.preview(copy)
        assertEquals(before, computer.everything())
        assertEquals(0, computer.changes)
        assertEquals(preview, computer.stores.merge(copy))
    }

    @Test fun copyingTwiceAddsNothingNew() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val once = computer.everything()
        val again = computer.take(phone)
        assertTrue(again.toString(), again.addsNothing)
        assertEquals(once, computer.everything())
    }

    @Test fun thereAndBackLeavesTheFirstDeviceAsItWas() = runBlocking {
        val phone = phone()
        val computer = computer()
        phone.details.importHistory(phone.history.snapshot())
        val lists = phone.local.playlists().map { it.id to it.trackIds }
        val likes = phone.local.likedIds()
        val plays = phone.history.snapshot().map { it.songId to it.timestamp }
        val details = phone.details.plays(0, Long.MAX_VALUE).map { it.id }.toSet()
        computer.take(phone)
        val back = phone.take(computer)
        assertTrue(back.toString(), back.addsNothing)
        assertEquals(lists, phone.local.playlists().map { it.id to it.trackIds })
        assertEquals(likes, phone.local.likedIds())
        assertEquals(plays, phone.history.snapshot().map { it.songId to it.timestamp })
        assertEquals(details, phone.details.plays(0, Long.MAX_VALUE).map { it.id }.toSet())
    }

    @Test fun nothingThatWasThereIsLost() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.local.setLiked("11", true)
        val mine = computer.local.createPlaylist("Road")
        computer.local.addTracks(mine, listOf("11"))
        computer.history.restore(listOf(play("11", "Something else", now + 1)))
        computer.choices.setMatch("key", MatchChoice("mine", "M", "M", 1))
        computer.settingsStore.setArtistBlocked("Quiet", true)
        computer.take(phone)
        // two playlists of the same name with different songs are two playlists
        assertEquals(listOf("Road", "Road"), computer.local.playlists().map { it.title })
        assertEquals(listOf("11"), computer.local.playlist(mine)!!.trackIds)
        // what was liked here stays the newest
        assertEquals("11", computer.local.likedIds().last())
        assertEquals(4, computer.history.snapshot().size)
        assertEquals("mine", computer.choices.matchFor("key")!!.videoId)
        assertEquals(setOf("Quiet", "Loud"), computer.settingsStore.copyLists().blocked.toSet())
    }

    @Test fun aGrownPlaylistGetsOnlyTheNewSongs() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        computer.local.updatePlaylist(id, "My road", null)
        phone.local.addTracks(id, listOf("12"))
        val result = computer.take(phone, setOf(CopyPart.PLAYLISTS))
        assertEquals(1, result.grownPlaylists)
        assertEquals(1, result.grownSongs)
        assertEquals("My road", computer.local.playlist(id)!!.title)
        assertEquals("local-bb", computer.local.playlist(id)!!.trackIds!!.last())
    }

    @Test fun aSongWhoseFileComesLaterIsFound() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        computer.library = computer.library + song("local-cc", "Only here", path = "E:\\New\\Only here.flac")
        val again = computer.take(phone)
        assertEquals(0, again.unmatchedCount)
        assertTrue("local-cc" in computer.local.playlists().single().trackIds!!)
        assertTrue("local-cc" in computer.local.likedIds())
        assertEquals(3, computer.local.playlists().single().trackIds!!.size)
    }

    @Test fun aFullDiskLeavesEverythingAsItWas() = runBlocking {
        val phone = phone()
        var refused = 0
        val names = computer().apply { take(phone) }.folder.list()!!.filter { it.endsWith(".json") }
        assertTrue(names.toString(), names.size >= 4)
        for (store in names) {
            val computer = computer()
            computer.local.setLiked("11", true)
            computer.history.restore(listOf(play("11", "Something else", now + 1)))
            val before = computer.everything()
            computer.broken += store
            val copy = CopyReader.read(phone.file())
            val problem = runCatching { computer.stores.merge(copy) }.exceptionOrNull()
            assertNotNull(store, problem)
            refused++
            assertEquals(store, CopyException.STORAGE_FULL, copyProblem(problem!!, computer.folder))
            assertEquals(store, before, computer.everything())
            assertEquals(0, computer.changes)
            computer.broken.clear()
            assertFalse(computer.take(phone).addsNothing)
        }
        assertEquals(names.size, refused)
    }

    @Test fun statisticsThatCannotBeWrittenUndoTheRest() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.history.restore(listOf(play("local-aa", "One", now + 70)))
        computer.details.importHistory(computer.history.snapshot())
        val before = computer.everything()
        computer.broken += "details.jsonl"
        val copy = CopyReader.read(phone.file())
        val problem = runCatching { computer.stores.merge(copy) }.exceptionOrNull()
        assertEquals(CopyException.STORAGE_FULL, copyProblem(problem!!, computer.folder))
        // the undo asks the statistics for the same thing again, so only what they hold counts
        computer.broken.clear()
        assertEquals(before, computer.everything())
    }

    @Test fun aSettingsFileThatCannotBeWrittenUndoesTheRest() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.settingsStore.setArtistBlocked("Quiet", true)
        val before = computer.local.exportJson()
        val copy = CopyReader.read(phone.file())
        computer.scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        assertNotNull(runCatching { computer.stores.merge(copy) }.exceptionOrNull())
        assertEquals(before, computer.local.exportJson())
        assertEquals(0, computer.guests.count(ServerType.YOUTUBE_MUSIC))
        assertEquals(0, computer.history.snapshot().size)
        assertEquals(0, computer.details.plays(0, Long.MAX_VALUE).size)
    }

    @Test fun aPlayOfAnImportIsNotCountedTwice() {
        val own = play("1", "Song", now, listened = 180_000)
        val fromSpotify = play("${IMPORTED_SONG_PREFIX}band|song", "Song", now + 185_000, listened = 184_000, origin = "spotify@5")
        val other = play("2", "Song", now + 60_000)
        assertEquals(0, HistoryMerge.additions(listOf(own), listOf(fromSpotify), 100).add.size)
        assertEquals(0, HistoryMerge.additions(listOf(fromSpotify), listOf(own), 100).add.size)
        // the same export brought in on both
        assertEquals(0, HistoryMerge.additions(listOf(fromSpotify), listOf(fromSpotify.copy(origin = "spotify@9")), 100).add.size)
        // two devices playing one song at about the same time are two plays
        assertEquals(1, HistoryMerge.additions(listOf(own), listOf(other), 100).add.size)
    }

    @Test fun aPlayThatWentOnGetsItsFullTimeAndAFullHistoryKeepsWhatItHas() {
        val short = play("1", "Song", now, listened = 10_000)
        val more = HistoryMerge.additions(listOf(short), listOf(short.copy(listenedMs = 90_000)), 10)
        assertEquals(90_000L, more.longer.single().second.listenedMs)
        assertEquals(0, HistoryMerge.additions(listOf(short.copy(listenedMs = 90_000)), listOf(short), 10).longer.size)
        val full = HistoryMerge.additions(listOf(short), (1..5).map { play("$it", "Song $it", now + it * 1_000_000L) }, 3)
        assertEquals(setOf(now + 5_000_000L, now + 4_000_000L), full.add.map { it.timestamp }.toSet())
        assertEquals(3, full.leftOut)
    }

    @Test fun statisticsStayOffWhereTheyAreOff() = runBlocking {
        val computer = computer().apply { detailsOn = false }
        val result = computer.take(phone())
        assertTrue(result.detailsHidden)
        assertEquals(listOf("live-0001"), computer.details.plays(0, Long.MAX_VALUE).map { it.id })
    }

    @Test fun matchingGoesByTagsAndByTheFileWhereTheySayTooLittle() {
        fun find(wanted: CopiedSong, vararg songs: Song) = CopyMatcher(songs.toList(), emptyMap()).find(wanted)?.id
        val wanted = CopiedSong("7", "Hello (feat. X)", "Band", "Best of", 200, "Band/Best of/01 Hello.mp3")
        assertEquals("b", find(wanted, song("a", "Hello", album = "First"), song("b", "Hello", album = "Best of")))
        assertEquals("a", find(wanted, song("a", "Hello", seconds = 203)))
        assertEquals(null, find(wanted, song("a", "Hello", seconds = 230)))
        assertEquals(null, find(wanted, song("a", "Hello", artist = "Other")))
        val untagged = CopiedSong("8", "Track 01", "Unknown Artist", "", 200, "Rips/CD/Track 01.wav")
        assertEquals(null, find(untagged, song("a", "Track 01", artist = "Unknown Artist", path = "/x/Track 02.wav")))
        assertEquals("a", find(untagged, song("a", "Track 01", artist = "Unknown Artist", path = "/x/CD/Track 01.wav")))
        assertEquals("w", CopyMatcher(emptyList(), mapOf("w" to LocalFile("x/01 Hello.mp3", "Hello", "Band", 200))).find(wanted)?.id)
    }
}

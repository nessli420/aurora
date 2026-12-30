package com.aurora.music.data.copying

import com.aurora.music.data.CopiedCover
import com.aurora.music.data.CoverImage
import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.FollowedArtist
import com.aurora.music.data.HiddenSong
import com.aurora.music.data.IMPORTED_SONG_PREFIX
import com.aurora.music.data.LocalFile
import com.aurora.music.data.LocalPlaylist
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MatchChoice
import com.aurora.music.data.ORIGIN_MIX
import com.aurora.music.data.Pin
import com.aurora.music.data.PlayContext
import com.aurora.music.data.PlayedTrack
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SmartPlaylist
import com.aurora.music.data.SmartRule
import com.aurora.music.data.SongEdits
import com.aurora.music.data.mergeNamespace
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        assertTrue(again.toString(), again.changesNothing)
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
        assertTrue(back.toString(), back.changesNothing)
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

    private fun CopyDevice.songs(id: String) = local.playlist(id)!!.trackIds!!
    private val lists = setOf(CopyPart.PLAYLISTS)

    @Test fun whatEitherSideAddsOrRemovesReachesTheOther() = runBlocking {
        val phone = device("phone", song("11", "One"), song("12", "Two"), song("13", "Three"), song("14", "Four"))
        val computer = device("computer", song("local-1", "One"), song("local-2", "Two"), song("local-3", "Three"), song("local-4", "Four"))
        val id = phone.local.createPlaylist("Road")
        phone.local.addTracks(id, listOf("11", "12", "13"))
        computer.take(phone)
        assertEquals(listOf("local-1", "local-2", "local-3"), computer.songs(id))
        // both change it before the next copy
        phone.local.removeTracks(id, listOf("11"))
        computer.local.removeTracks(id, listOf("local-2"))
        computer.local.addTracks(id, listOf("local-4"))
        val before = computer.everything()
        val preview = computer.stores.preview(CopyReader.read(phone.file()))
        assertEquals(before, computer.everything())
        val there = computer.take(phone)
        assertEquals(preview, there)
        assertEquals(listOf(1, 0, 1), listOf(there.grownPlaylists, there.grownSongs, there.cutSongs))
        assertFalse(there.changesNothing)
        assertEquals(listOf("local-3", "local-4"), computer.songs(id))
        val back = phone.take(computer)
        assertEquals(listOf(1, 1, 1), listOf(back.grownPlaylists, back.grownSongs, back.cutSongs))
        assertEquals(listOf("13", "14"), phone.songs(id))
        assertTrue(computer.take(phone).changesNothing)
        // put back on the one that got the removal
        computer.local.addTracks(id, listOf("local-1"))
        phone.take(computer)
        assertEquals(listOf("13", "14", "11"), phone.songs(id))
        assertEquals(0, phone.take(computer).unmatchedCount)
    }

    @Test fun aRemovedSongStaysAwayWhenTheOtherSideStillHasIt() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        val lent = "s1${MERGE_NAMESPACE_SEP}9"
        computer.local.removeTracks(id, listOf("local-aa", lent))
        // the copy goes the other way first
        assertTrue(computer.take(phone, lists).changesNothing)
        assertEquals(1, computer.songs(id).size)
        assertEquals(2, phone.take(computer, lists).cutSongs)
        assertEquals(listOf("13"), phone.songs(id))
        assertEquals(emptyList<SavedTrack>(), phone.local.playlist(id)!!.foreign.orEmpty())
    }

    @Test fun aRemovalIsKnownAfterTheFileIsGoneToo() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        phone.local.removeTracks(id, listOf("11"))
        phone.library = phone.library.filterNot { it.id == "11" }
        val result = computer.take(phone, lists)
        assertEquals(1, result.cutSongs)
        assertFalse("local-aa" in computer.songs(id))
        assertEquals(listOf(UnmatchedSong("Only here", "Band")), result.unmatched)
    }

    @Test fun aRemovalReachesTheOneThatHoldsItUnderAnotherId() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        // its file never came here
        phone.local.removeTracks(id, listOf("13"))
        assertEquals(1, computer.take(phone, lists).cutSongs)
        assertEquals(listOf("local-aa", "s1${MERGE_NAMESPACE_SEP}9"), computer.songs(id))
        // the other files got new ids after a rebuilt index
        phone.library = listOf(song("91", "One"), song("92", "Two"), song("93", "Only here"))
        computer.local.removeTracks(id, listOf("local-aa"))
        phone.take(computer, lists)
        assertEquals(listOf("s1${MERGE_NAMESPACE_SEP}9"), phone.songs(id))
        assertTrue(computer.take(phone, lists).changesNothing)
    }

    @Test fun aCopyWithoutTimesOnlyAdds() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val copy = CopyReader.read(phone.file())
        val old = LocalPlaylist(copy.playlists.single().id, "Road", "", listOf("12"))
        val result = computer.stores.merge(CopyPackage("Old", lists, copy.songs, listOf(old)))
        assertEquals(listOf(1, 0), listOf(result.grownSongs, result.cutSongs))
        assertEquals(4, computer.songs(old.id).size)
    }

    @Test fun guestPlaylistsFollowToo() = runBlocking {
        val type = ServerType.SOUNDCLOUD
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.guests.playlists(type).single().id
        phone.guests.addToPlaylist(type, id, listOf(Song("sc2", "Rain", "C", "", "", 90)))
        phone.guests.changePlaylist(type, id) { p -> p.copy(songs = p.songs!!.filterNot { it.id == "sc1" }) }
        computer.guests.addToPlaylist(type, id, listOf(Song("sc3", "Sun", "C", "", "", 90)))
        val result = computer.take(phone, lists)
        assertEquals(listOf(1, 1), listOf(result.grownSongs, result.cutSongs))
        assertEquals(listOf("sc3", "sc2"), computer.guests.playlist(type, id)!!.songIds)
        phone.take(computer, lists)
        assertEquals(listOf("sc2", "sc3"), phone.guests.playlist(type, id)!!.songIds)
        assertTrue(computer.take(phone, lists).changesNothing)
    }

    @Test fun theLastNameEndsUpOnBoth() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        fun CopyDevice.title() = local.playlist(id)!!.title
        phone.local.updatePlaylist(id, "Night road", "")
        val before = computer.everything()
        val preview = computer.stores.preview(CopyReader.read(phone.file(lists)))
        assertEquals(before, computer.everything())
        val result = computer.take(phone, lists)
        assertEquals(preview, result)
        assertEquals(listOf(1, 0, 0), listOf(result.renamed, result.grownPlaylists, result.cutSongs))
        assertFalse(result.changesNothing)
        assertEquals(1, computer.local.playlists().size)
        assertEquals("Night road", computer.title())
        assertEquals(3, computer.songs(id).size)
        assertTrue(phone.take(computer, lists).changesNothing)
        // both rename it, and the later one wins whichever way it is copied first
        phone.local.updatePlaylist(id, "First", null)
        Thread.sleep(5)
        computer.local.updatePlaylist(id, "Second", null)
        assertTrue(computer.take(phone, lists).changesNothing)
        assertEquals("Second", computer.title())
        assertEquals(1, phone.take(computer, lists).renamed)
        assertEquals("Second", phone.title())
        // a new name and a new song at once
        phone.local.updatePlaylist(id, "Third", null)
        phone.local.addTracks(id, listOf("12"))
        val both = computer.take(phone, lists)
        assertEquals(listOf(1, 1, 1), listOf(both.renamed, both.grownPlaylists, both.grownSongs))
        assertEquals("Third", computer.title())
        // saving it with the same name is no rename
        val at = phone.local.playlist(id)!!.named
        phone.local.updatePlaylist(id, "Third", "About it")
        assertEquals(at, phone.local.playlist(id)!!.named)
    }

    @Test fun aGuestPlaylistTakesTheNameAlongToo() = runBlocking {
        val type = ServerType.SOUNDCLOUD
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.guests.playlists(type).single().id
        phone.guests.changePlaylist(type, id) { it.copy(name = "Rain clouds") }
        assertEquals(1, computer.take(phone, lists).renamed)
        assertEquals("Rain clouds", computer.guests.playlists(type).single().name)
        assertEquals(listOf("sc1"), computer.guests.playlist(type, id)!!.songIds)
        assertTrue(phone.take(computer, lists).changesNothing)
        assertTrue(computer.take(phone, lists).changesNothing)
    }

    @Test fun theLastDescriptionEndsUpOnBoth() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        fun CopyDevice.about() = local.playlist(id)!!.subtitle
        phone.local.updatePlaylist(id, "Road", "For the car")
        val before = computer.everything()
        val preview = computer.stores.preview(CopyReader.read(phone.file(lists)))
        assertEquals(before, computer.everything())
        val result = computer.take(phone, lists)
        assertEquals(preview, result)
        assertEquals(listOf(1, 0, 0), listOf(result.described, result.renamed, result.same[CopyPart.PLAYLISTS]!! - 2))
        assertFalse(result.changesNothing)
        assertEquals("For the car", computer.about())
        assertTrue(phone.take(computer, lists).changesNothing)
        // both change it, and the later one wins whichever way it is copied first
        phone.local.updatePlaylist(id, null, "First")
        Thread.sleep(5)
        computer.local.updatePlaylist(id, null, "Second")
        assertTrue(computer.take(phone, lists).changesNothing)
        assertEquals(1, phone.take(computer, lists).described)
        assertEquals("Second", phone.about())
        // a new name leaves the description alone, and the other way around
        phone.local.updatePlaylist(id, "Night road", "Second")
        computer.local.updatePlaylist(id, "Road", "Third")
        assertEquals(listOf(1, 0), computer.take(phone, lists).let { listOf(it.renamed, it.described) })
        assertEquals(listOf(0, 1), phone.take(computer, lists).let { listOf(it.renamed, it.described) })
        assertEquals(listOf("Night road", "Third"), phone.local.playlist(id)!!.let { listOf(it.title, it.subtitle) })
        // one that was taken away goes there too
        phone.local.updatePlaylist(id, null, "")
        assertEquals(1, computer.take(phone, lists).described)
        assertEquals("", computer.about())
    }

    @Test fun aDescriptionFromBeforeTheTimesOnlyFillsAnEmptyPlace() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        fun old(text: String) = CopyPackage("Old", lists, playlists = listOf(LocalPlaylist(id, "Road", text)))
        assertTrue(computer.stores.merge(old("")).changesNothing)
        assertEquals(1, computer.stores.merge(old("From before")).described)
        assertTrue(computer.stores.merge(old("Another")).changesNothing)
        assertEquals("From before", computer.local.playlist(id)!!.subtitle)
        computer.local.updatePlaylist(id, null, "")
        assertTrue(computer.stores.merge(old("From before")).changesNothing)
        assertEquals("", computer.local.playlist(id)!!.subtitle)
    }

    @Test fun aGuestPlaylistTakesTheDescriptionAlongToo() = runBlocking {
        val type = ServerType.SOUNDCLOUD
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.guests.playlists(type).single().id
        phone.guests.changePlaylist(type, id) { it.copy(description = "Wet") }
        assertEquals(listOf(1, 0), computer.take(phone, lists).let { listOf(it.described, it.renamed) })
        assertEquals("Wet", computer.guests.playlist(type, id)!!.description)
        assertTrue(phone.take(computer, lists).changesNothing)
    }

    private fun CopyDevice.cover(id: String): Int? = covers.url(id)?.let { java.io.File(it.removePrefix("file://")).readBytes().let { jpeg -> jpeg[jpeg.size - 3].toInt() } }

    @Test fun theLastCoverEndsUpOnBoth() = runBlocking {
        val phone = phone()
        val computer = computer()
        val id = phone.local.playlists().single().id
        val clouds = phone.guests.playlists(ServerType.SOUNDCLOUD).single().id
        phone.covers.set(id, CoverImage(jpeg(1)))
        phone.covers.set(clouds, CoverImage(jpeg(2)))
        phone.covers.set("account::pl", CoverImage(jpeg(3)))
        // a new playlist has its cover from the start, which is no change to one that was there
        assertEquals(0, computer.take(phone).covered)
        assertEquals(listOf(1, 2, null), listOf(computer.cover(id), computer.cover(clouds), computer.cover("account::pl")))
        assertTrue(phone.take(computer, lists).changesNothing)
        assertTrue(computer.take(phone, lists).changesNothing)

        phone.covers.set(id, CoverImage(jpeg(4)))
        val before = computer.everything()
        val preview = computer.stores.preview(CopyReader.read(phone.file(lists)))
        assertEquals(before, computer.everything())
        val result = computer.take(phone, lists)
        assertEquals(preview, result)
        assertEquals(1, result.covered)
        assertFalse(result.changesNothing)
        assertEquals(4, computer.cover(id))
        // what a download of it wore is told along
        assertEquals(listOf(id), computer.dressed.map { it.first })
        assertTrue(jpeg(1).contentEquals(computer.dressed.single().second!!.jpeg))

        // both change it, and the later one wins whichever way it is copied first
        phone.covers.set(id, CoverImage(jpeg(5)))
        Thread.sleep(5)
        computer.covers.set(id, CoverImage(jpeg(6)))
        assertTrue(computer.take(phone, lists).changesNothing)
        assertEquals(1, phone.take(computer, lists).covered)
        assertEquals(listOf(6, 6), listOf(phone.cover(id), computer.cover(id)))
        // one that was taken away goes there too, also after a restart
        phone.covers.set(id, null)
        assertEquals(CopiedCover::class, com.aurora.music.data.PlaylistCovers(phone.folder, { it }).copied(id)!!::class)
        assertEquals(1, computer.take(phone, lists).covered)
        assertNull(computer.cover(id))
        assertTrue(phone.take(computer, lists).changesNothing)
        assertEquals(2, computer.cover(clouds))
    }

    @Test fun aCoverThatCannotBeKeptTakesTheWholeCopyBack() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        computer.covers.set(id, CoverImage(jpeg(1)))
        Thread.sleep(5)
        phone.covers.set(id, CoverImage(jpeg(2)))
        phone.local.updatePlaylist(id, "Night road", null)
        phone.settingsStore.saveSmartPlaylist(SmartPlaylist("smart-2", "More"))
        val before = computer.everything()
        // the statistics come after the covers
        computer.broken += "details.jsonl"
        phone.details.add(listOf(measured("live-0002", "12", "Two", now + 50_000)))
        assertTrue(runCatching { computer.take(phone) }.isFailure)
        assertEquals(before, computer.everything())
        assertEquals(1, computer.cover(id))
        assertEquals(0, computer.dressed.size)
    }

    @Test fun aCoverFromBeforeTheTimesOnlyFillsAnEmptyPlace() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        fun old(mark: Int) = CopyPackage("Old", lists, playlists = listOf(LocalPlaylist(id, "Road")), covers = mapOf(id to CopiedCover(jpeg(mark), null), "local-pl-gone" to CopiedCover(jpeg(9), 5)))
        assertEquals(1, computer.stores.merge(old(1)).covered)
        assertTrue(computer.stores.merge(old(2)).changesNothing)
        assertEquals(1, computer.cover(id))
        // of a playlist that isn't here
        assertNull(computer.cover("local-pl-gone"))
        computer.covers.forget(id)
        assertNull(computer.covers.copied(id))
    }

    @Test fun onlyPlaylistsMadeInAuroraCanBeSyncedAlone() = runBlocking {
        val phone = phone()
        val road = phone.local.playlists().single().id
        val smart = phone.settingsStore.copyLists().smart.single()
        val mix = phone.local.createPlaylist("Mix of the day").also { phone.local.setOrigin(it, ORIGIN_MIX) }
        val spotify = mergeNamespace(Session("", "me", "", "", ServerType.SPOTIFY)) + MERGE_NAMESPACE_SEP
        assertEquals(OnePlaylist(road, "Road"), phone.stores.playlist(road))
        assertEquals(OnePlaylist(smart.id!!, smart.name!!), phone.stores.playlist(smart.id!!))
        for (id in listOf(mix, phone.guests.playlists(ServerType.SOUNDCLOUD).single().id, "37i9dQZF1DX", "${spotify}37i9dQZF1DX", "")) assertNull(id, phone.stores.playlist(id))
    }

    @Test fun aNameWithoutATimeOrWithoutLettersChangesNothing() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val id = phone.local.playlists().single().id
        for (p in listOf(LocalPlaylist(id, "Older version"), LocalPlaylist(id, " ", named = now * 2)))
            assertTrue(computer.stores.merge(CopyPackage("Old", lists, playlists = listOf(p))).changesNothing)
        assertEquals("Road", computer.local.playlist(id)!!.title)
        // a clock that runs far ahead doesn't hold on to its name
        computer.stores.merge(CopyPackage("Ahead", lists, playlists = listOf(LocalPlaylist(id, "Ahead", named = now * 2))))
        assertEquals("Ahead", computer.local.playlist(id)!!.title)
        computer.local.updatePlaylist(id, "Mine", null)
        assertEquals(now * 2 + 1, computer.local.playlist(id)!!.named)
    }

    @Test fun aSmartPlaylistFollowsTheLastChange() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        suspend fun CopyDevice.smart() = settingsStore.copyLists().smart.single()
        phone.settingsStore.saveSmartPlaylist(phone.smart())
        assertTrue(computer.take(phone, lists).changesNothing)
        phone.settingsStore.saveSmartPlaylist(phone.smart().copy(name = "Newer", rules = listOf(SmartRule("artist", "contains", "b"))))
        val before = computer.everything()
        assertEquals(1, computer.stores.preview(CopyReader.read(phone.file(lists))).renewedSmart)
        assertEquals(before, computer.everything())
        // an older version coming in changes nothing
        assertTrue(phone.take(computer, lists).changesNothing)
        assertEquals(1, computer.take(phone, lists).renewedSmart)
        assertEquals(phone.smart(), computer.smart())
        computer.settingsStore.saveSmartPlaylist(computer.smart().copy(limit = 25))
        assertEquals(1, phone.take(computer, lists).renewedSmart)
        assertEquals(25, phone.smart().limit)
        assertEquals("Newer", phone.smart().name)
    }

    @Test fun removalsAreNotRememberedForever() {
        val ids = (1..5_000).map { "$it" }
        val times = SongEdits.noted(mapOf("0" to 5_000_000L), ids + "0", listOf("0"), now = 1_000)!!
        assertEquals(2_001, times.size)
        // later than what was known, whatever the clock says
        assertEquals(5_000_001L, times.values.max())
        assertEquals(5_000_000L, times["0"])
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
            assertFalse(computer.take(phone).changesNothing)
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

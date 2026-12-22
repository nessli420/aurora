package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private class Device(override var songs: List<Song>) : LocalCatalog by NoDeviceFiles {
        constructor(vararg songs: Song) : this(songs.toList())
        override fun song(id: String): Song? = songs.firstOrNull { it.id == id }
    }

    private fun song(id: String, title: String, path: String = "/Music/$title.flac", artist: String = "Artist", seconds: Int = 200) =
        Song(id, title, artist, "Album", "", seconds, path = path)

    private fun store(name: String = "store") = LocalStore(temp.root.resolve(name).apply { mkdirs() })

    private fun LocalStore.holding(vararg ids: String): String {
        ids.forEach { setLiked(it, true) }
        return createPlaylist("Mine").also { addTracks(it, ids.toList()) }
    }

    private fun LocalStore.ids(playlist: String) = playlist(playlist)!!.trackIds

    @Test fun aPlaylistDoesNotLookEmptyWhileTheSongsAreStillBeingRead() = runBlocking {
        val device = object : LocalCatalog by NoDeviceFiles {
            override var songs = emptyList<Song>()
            override var isLoaded = false
            override fun song(id: String) = songs.firstOrNull { it.id == id }
        }
        val store = store()
        store.holding("12", "13", "14")
        val backend = LocalBackend(device, store, Session("local", "Me", "", "local", ServerType.LOCAL))
        assertEquals(listOf(3 to "3 songs"), backend.allPlaylists().map { it.songCount to it.subtitle })
        device.songs = listOf(song("12", "A"))
        device.isLoaded = true
        assertEquals(listOf(1 to "1 song"), backend.allPlaylists().map { it.songCount to it.subtitle })
    }

    @Test fun likesAndPlaylistsGoWithTheFileWhenItsNumberChanges() {
        val store = store()
        val playlist = store.holding("12", "13")
        store.follow(Device(song("12", "A"), song("13", "B")))
        // the number the liked song had is another song's now
        store.follow(Device(song("99", "A"), song("12", "C"), song("5", "B")))
        assertEquals(setOf("99", "5"), store.likedIds())
        assertEquals(listOf("99", "5"), store.ids(playlist))
    }

    @Test fun twoFilesCanTradeTheirNumbers() {
        val store = store()
        val playlist = store.holding("1", "2")
        store.setLiked("2", false)
        store.follow(Device(song("1", "A"), song("2", "B")))
        store.follow(Device(song("1", "B"), song("2", "A")))
        assertEquals(setOf("2"), store.likedIds())
        assertEquals(listOf("2", "1"), store.ids(playlist))
    }

    @Test fun aBackupFindsItsSongsOnAnotherDevice() = runBlocking {
        val phone = store("phone")
        val playlist = phone.holding("12", "13")
        phone.follow(Device(song("12", "A", "/storage/emulated/0/Music/Best Of/a.flac"), song("13", "B", "/storage/emulated/0/Music/Live/b.flac")))
        val pc = store("pc")
        pc.replaceBackupJson(BackupArchive.decodeJson(com.google.gson.Gson().toJson(AuroraBackup(localStore = phone.exportJson()))).localStore)
        val device = Device(song("local-1", "A", "D:\\Music\\Album\\a.flac"), song("local-2", "A", "D:\\Music\\Best Of\\a.flac", seconds = 202),
            song("local-3", "B", "D:\\Music\\Live\\b.flac"), song("12", "Other"))
        val backend = LocalBackend(device, pc, Session.local())
        assertEquals(setOf("local-2", "local-3"), backend.starredIds())
        assertEquals(listOf("local-2", "local-3"), backend.playlistEntries(playlist)!!.map { it.id })
        // and a new start finds them saved that way
        assertTrue(pc.flushNow())
        assertEquals(setOf("local-2", "local-3"), store("pc").likedIds())
    }

    @Test fun aSongOfAChosenFolderKeepsItsLikeOnceThePhoneIndexesIt() {
        val store = store()
        store.setLiked("local-doc-1", true)
        store.follow(Device(song("local-doc-1", "A")))
        store.follow(Device(song("77", "A")))
        assertEquals(setOf("77"), store.likedIds())
    }

    @Test fun theSongsOfACueSheetStayApart() {
        val store = store()
        store.setLiked("7-cue-2", true)
        val disc = "/Music/disc.flac"
        store.follow(Device(song("7-cue-1", "One", disc, seconds = 100), song("7-cue-2", "Two", disc, seconds = 300)))
        store.follow(Device(song("8-cue-1", "One", disc, seconds = 100), song("8-cue-2", "Two", disc, seconds = 300)))
        assertEquals(setOf("8-cue-2"), store.likedIds())
        // without its sheet only the whole disc is left, which nobody liked
        store.follow(Device(song("8", "disc", disc, seconds = 400)))
        assertEquals(setOf("8-cue-2"), store.likedIds())
    }

    @Test fun aFileThatIsGoneWaitsAndNoOtherSongTakesItsLike() {
        val store = store()
        val playlist = store.holding("12")
        store.follow(Device(song("12", "A"), song("13", "B")))
        store.follow(Device(song("12", "C", seconds = 90), song("13", "B")))
        assertTrue(store.likedIds().none { it == "12" || it == "13" })
        store.follow(Device(song("12", "C", seconds = 90), song("40", "A")))
        assertEquals(setOf("40"), store.likedIds())
        assertEquals(listOf("40"), store.ids(playlist))
    }

    @Test fun aMemoryCardThatIsOutLosesNothing() {
        val store = store()
        store.setLiked("12", true)
        store.follow(Device(song("12", "A", "/storage/CARD/A.flac"), song("13", "B")))
        store.follow(Device(song("13", "B")))
        assertEquals(setOf("12"), store.likedIds())
        store.follow(Device(song("13", "B"), song("90", "A", "/storage/CARD/A.flac")))
        assertEquals(setOf("90"), store.likedIds())
    }

    @Test fun aCopyStandsInOnlyUntilTheCardIsBack() {
        val store = store()
        val playlist = store.holding("12")
        val card = song("12", "A", "/storage/CARD/A.flac")
        val phone = listOf(song("13", "A", "/storage/emulated/0/Music/A.flac"), song("14", "B"))
        store.follow(Device(phone + card))
        val without = Device(phone)
        store.follow(without)
        assertEquals(listOf("13"), store.ids(playlist))
        // with another like and a new start before the card is back
        store.setLiked("14", true)
        store.follow(without)
        assertTrue(store.flushNow())
        val later = store()
        later.follow(Device(phone.toList()))
        later.follow(Device(phone + card))
        assertEquals(setOf("12", "14"), later.likedIds())
        assertEquals(listOf("12"), later.ids(playlist))
    }

    @Test fun aCopyStandsInForOneFileOnly() {
        val store = store()
        val playlist = store.holding("1", "2")
        val card = listOf(song("1", "A", "/storage/CARD/a.flac"), song("2", "A", "/storage/CARD/Best Of/a.flac"))
        val copy = song("3", "A", "/Music/a.flac")
        store.follow(Device(card))
        store.follow(Device(copy))
        assertEquals(listOf("3", "2"), store.ids(playlist))
        store.follow(Device(card + copy))
        assertEquals(listOf("1", "2"), store.ids(playlist))
    }

    @Test fun onAnotherDeviceASongOfTheSameLengthTakesNoLike() {
        val store = store()
        store.holding("12", "13")
        store.follow(Device(song("12", "A", seconds = 200), song("13", "B", seconds = 300)))
        store.follow(Device(song("12", "C", seconds = 200), song("13", "D", seconds = 90)))
        assertTrue(store.likedIds().none { it == "12" || it == "13" })
    }

    @Test fun aRenamedOrRetaggedFileStaysLiked() {
        val store = store()
        store.setLiked("12", true)
        store.follow(Device(song("12", "A")))
        store.follow(Device(song("12", "A (Remaster)", "/Music/A.flac")))
        store.follow(Device(song("12", "Another Title", "/Music/New name.flac", "Somebody")))
        assertEquals(setOf("12"), store.likedIds())
        store.follow(Device(song("30", "Another Title", "/Music/New name.flac", "Somebody"), song("12", "C", seconds = 90)))
        assertEquals(setOf("30"), store.likedIds())
    }

    @Test fun twoCopiesThatAreBothInAListStayTwo() {
        val store = store()
        val playlist = store.holding("1", "2")
        store.follow(Device(song("1", "A", "/Music/a.flac"), song("2", "A", "/Music/Copy/a.flac")))
        store.follow(Device(song("2", "A", "/Music/Copy/a.flac")))
        assertEquals(listOf("1", "2"), store.ids(playlist))
    }

    @Test fun untaggedTracksAreNotTakenForEachOther() {
        val store = store()
        store.setLiked("1", true)
        store.follow(Device(song("1", "Track 01", "/Music/Rip/01.mp3", "Unknown Artist", 180)))
        store.follow(Device(song("8", "Track 01", "/Music/Other/01.mp3", "Unknown Artist", 183), song("9", "Track 01", "/Music/Other/1.mp3", "Unknown Artist", 180)))
        assertEquals(setOf("1"), store.likedIds())
        store.follow(Device(song("10", "Track 01", "/Moved/01.mp3", "Unknown Artist", 180)))
        assertEquals(setOf("10"), store.likedIds())
    }

    @Test fun aNewLikeIsFollowedToo() {
        val store = store()
        val first = Device(song("1", "A"), song("2", "B"))
        store.follow(first)
        store.setLiked("2", true)
        store.follow(first)
        store.follow(Device(song("2", "A"), song("1", "B")))
        assertEquals(setOf("1"), store.likedIds())
    }

    @Test fun followingDoesNotKeepAFailedRestoreFromBeingTakenBack() = runBlocking {
        val store = store()
        store.setLiked("mine", true)
        val token = store.replaceBackupJson("""{"likedIds":["12"],"files":{"12":{"path":"/Music/A.flac","title":"A","artist":"Artist","durationSec":200}}}""")
        store.follow(Device(song("99", "A")))
        assertEquals(setOf("99"), store.likedIds())
        assertTrue(store.rollbackBackup(token))
        assertEquals(setOf("mine"), store.likedIds())
    }

    @Test fun aSongSavedInAMixIsFoundUnderItsNewId() = runBlocking {
        val device = Device(song("12", "Other"), song("99", "A"))
        val local = PlaybackSourceIdentity.fromSession(Session.local(), "")
        assertEquals("99", device.idNow(song("12", "A").copy(playbackSource = local)))
        val merged = mergeNamespace(Session.local()) + MERGE_NAMESPACE_SEP
        assertEquals("${merged}99", device.idNow(song("${merged}12", "A").copy(playbackSource = local)))
        // a server's song with the same number is that server's
        assertEquals("12", device.idNow(song("12", "A")))
    }

    @Test fun aSongOfAMixThatIsStillInItsPlaceIsNotSearchedFor() = runBlocking {
        val saved = song("12", "A").copy(playbackSource = PlaybackSourceIdentity.fromSession(Session.local(), ""))
        val device = object : LocalCatalog by NoDeviceFiles {
            override val songs: List<Song> get() = error("The whole library, for every song of a mix")
            override fun song(id: String) = saved
        }
        assertEquals("12", device.idNow(saved))
    }
}

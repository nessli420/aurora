package com.aurora.music.desktop.library

import com.aurora.music.data.EverySource
import com.aurora.music.data.ListenBrainzAccount
import com.aurora.music.data.LocalBackend
import com.aurora.music.data.LocalStore
import com.aurora.music.data.RatingCenter
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.albumSubject
import com.aurora.music.data.ratingSubject
import com.aurora.music.desktop.audio.decode.DecoderInterruptedException
import com.aurora.music.desktop.audio.decode.DiscTrack
import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import com.aurora.music.desktop.audio.decode.TestAssets
import com.aurora.music.desktop.audio.decode.openSong
import com.aurora.music.desktop.audio.decode.sacdImage
import com.aurora.music.desktop.audio.decode.taggedFlac
import com.aurora.music.desktop.audio.decode.taggedMp3
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.desktop.platform.openDesktopUri
import com.aurora.music.desktop.platform.pathKey
import com.aurora.music.ui.rating.FakeMusicBrainzLogin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO

class FolderLibraryTest {
    @get:Rule val temp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val probes = AtomicInteger()
    private val mp3Cover = image(4, 4)
    private val flacCover = image(6, 6)
    private lateinit var music: File
    private lateinit var index: File
    private lateinit var mp3: File

    @Before fun setUp() {
        music = temp.newFolder("Música ü")
        index = temp.newFolder("index")
        mp3 = write("Aurora Artist/Aurora Album/01 gapless ü.mp3", taggedMp3(TestAssets.file("gapless.mp3").readBytes(), mp3Cover))
        write("Low Bits/02 a.flac", flac("TITLE=Second", "TRACKNUMBER=2", "REPLAYGAIN_TRACK_GAIN=-3.50 dB", "REPLAYGAIN_ALBUM_GAIN=-4.25 dB"))
        write("Low Bits/01 b.flac", flac("TITLE=First", "TRACKNUMBER=1", "R128_TRACK_GAIN=-2560"))
        write("Loose/untagged.wav", wav(seconds = 2))
        write("Loose/cover.png", image(8, 8))
        write("notes.txt", "not audio".toByteArray())
    }

    @After fun tearDown() = runBlocking { scope.coroutineContext.job.cancelAndJoin() }

    private fun write(path: String, bytes: ByteArray) = File(music, path).apply { parentFile.mkdirs(); writeBytes(bytes) }

    private fun image(width: Int, height: Int): ByteArray = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply { setRGB(1, 1, 0x20c060 + width) }, "png", it)
    }.toByteArray()

    private fun flac(vararg comments: String) = taggedFlac(TestAssets.file("lowbits-24.flac").readBytes(),
        listOf("ARTIST=Aurora", "ALBUMARTIST=Aurora Ensemble", "ALBUM=Precision", "DATE=2024-05-01", "GENRE=Test") + comments, flacCover)

    private fun wav(seconds: Int) = wavBytes(44_100, 2, 16, 44_100 * seconds) { frame, _ -> frame % 64 }

    private fun library(vararg roots: File, scope: CoroutineScope = this.scope, drivesLeaveFolders: Boolean = true) =
        FolderLibrary(index, folders = { roots.map { it.path } }, fileUri = ::desktopFileUri, scope = scope,
            probe = { file, interrupt -> probes.incrementAndGet(); FfmpegDecoder.probe(file, interrupt) }, drivesLeaveFolders = drivesLeaveFolders)

    @Test fun aGuestOnOneTrackKeepsTheAlbumsArtist() = runBlocking {
        fun track(artist: String) = taggedFlac(TestAssets.file("lowbits-24.flac").readBytes(), listOf("ALBUM=Discovery", "ARTIST=$artist"), flacCover)
        write("Discovery/1.flac", track("Daft Punk"))
        write("Discovery/2.flac", track("Daft Punk feat. Pharrell Williams"))
        val library = library(music)
        library.ensureLoaded()
        assertEquals("Daft Punk", library.albums.single { it.title == "Discovery" }.artist)
    }

    @Test fun scanReadsTagsFormatsAndCovers() = runBlocking {
        write("Loose/broken.mp3", ByteArray(512) { 7 })
        val library = library(music)
        library.ensureLoaded()
        assertEquals(5, probes.get())
        assertEquals(4, library.songs.size)
        assertEquals(1, library.revision.value)

        val song = library.songs.single { it.suffix == "mp3" }
        assertTrue(song.id, song.id.matches(Regex("local-[0-9a-f]{40}")))
        assertEquals("Gapless ü 音", song.title)
        assertEquals("Aurora Artist", song.artist)
        assertEquals("Aurora Album", song.album)
        assertEquals(desktopFileUri(mp3.path), song.streamUrl)
        assertEquals(mp3.path, song.path)
        assertEquals(48_000, song.sampleRateHz)
        assertEquals(0, song.bitDepth)
        assertTrue(song.bitrateKbps > 0)
        assertEquals(-6.2f, song.replayGainTrack)
        assertEquals(1.5f, song.replayGainAlbum)
        assertEquals("Ambient", song.genre)
        assertArrayEquals(mp3Cover, openDesktopUri(song.artworkUrl)!!.use { it.readBytes() })
        assertEquals(song, library.song(song.id))

        val loose = library.songs.single { it.suffix == "wav" }
        assertEquals("untagged", loose.title)
        assertEquals("Unknown Artist", loose.artist)
        assertEquals("Loose", loose.album)
        assertEquals(2, loose.durationSec)
        assertEquals(44_100, loose.sampleRateHz)
        assertEquals(16, loose.bitDepth)
        assertEquals(1411, loose.bitrateKbps)
        assertEquals(desktopFileUri(File(music, "Loose/cover.png").path), loose.artworkUrl)

        val first = library.songs.single { it.title == "First" }
        assertEquals(24, first.bitDepth)
        assertEquals(-5f, first.replayGainTrack)
        assertEquals(-3.5f, library.songs.single { it.title == "Second" }.replayGainTrack)
        assertEquals(2, File(index, "covers").list()!!.size)

        val precision = library.albums.single { it.title == "Precision" }
        assertEquals("Aurora Ensemble", precision.artist)
        assertEquals(2024, precision.year)
        assertEquals(listOf("First", "Second"), library.songsByAlbumId(precision.id).map { it.title })
        assertEquals("Various Artists", library.albums.single { it.title == "Aurora Album" }.artist)
        assertEquals("Unknown Artist", library.albums.single { it.title == "Loose" }.artist)

        assertEquals(setOf("Aurora", "Aurora Artist", "Unknown Artist"), library.artists.map { it.name }.toSet())
        val aurora = library.artists.single { it.name == "Aurora" }
        assertEquals(aurora, library.artist(aurora.id))
        assertEquals(setOf("First", "Second"), library.songsByArtistId(aurora.id).map { it.title }.toSet())
        assertEquals(listOf(precision.id), library.albumsByArtistId(aurora.id).map { it.id })

        val root = "Computer/" + music.path.replace('\\', '/').trim('/')
        assertEquals(root, library.folderRoot)
        assertEquals(listOf("Aurora Artist", "Loose", "Low Bits") to emptyList<Any>(), library.browse(""))
        assertEquals(listOf("untagged"), library.browse("$root/Loose").second.map { it.title })

        assertEquals(song.streamUrl, library.findMatch("Aurora Artist", "Gapless ü 音", 0)?.streamUrl)
        assertEquals(loose.streamUrl, library.findMatch("Unknown Artist", "untagged", 5)?.streamUrl)
        assertNull(library.findMatch("Someone else", "untagged", 2))

        val backend = LocalBackend(library, LocalStore(temp.newFolder("store")), Session("On this device", "Local Library", "", "local", ServerType.LOCAL))
        val folders = backend.browseFolder("")!!
        assertEquals(listOf("$root/Aurora Artist", "$root/Loose", "$root/Low Bits"), folders.folders.map { it.id })
        assertEquals(listOf("First", "Second"), backend.detail("album", precision.id)!!.tracks.map { it.title })
    }

    @Test fun likedSongsKeepsArtworkOnTheTrackAndLeavesTheCollectionCoverToTheTheme() = runBlocking {
        val library = library(music)
        library.ensureLoaded()
        val backend = LocalBackend(library, LocalStore(temp.newFolder("likes")), Session("On this device", "Local Library", "", "local", ServerType.LOCAL))
        val repository = com.aurora.music.data.MusicRepository({ backend },
            com.aurora.music.data.DownloadManager(temp.newFolder("downloads"), { "file://$it" }, { null }), mapping = kotlin.coroutines.EmptyCoroutineContext)
        val liked = library.songs.first { it.artworkUrl.isNotBlank() }
        repository.setStarred(liked.id, true)

        val page = repository.detail("liked", "liked")!!
        assertEquals("", page.info.artUrl)
        assertEquals(liked.artworkUrl, page.tracks.single().artworkUrl)
    }

    @Test fun aCueSheetSplitsItsAlbumFileIntoTracks() = runBlocking {
        val album = write("Concertos/Romantic Piano Concerto.wav", wav(seconds = 30))
        write("Concertos/Romantic Piano Concerto.cue", """
            REM DATE 1991
            PERFORMER "Piers Lane"
            TITLE "Romantic Piano Concerto"
            FILE "Romantic Piano Concerto.flac" WAVE
              TRACK 01 AUDIO
                TITLE "Moderato"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Andante"
                INDEX 01 00:12:00
              TRACK 03 AUDIO
                TITLE "Scherzo"
                INDEX 01 00:21:37
        """.trimIndent().toByteArray(Charsets.ISO_8859_1))
        val library = library(music)
        library.ensureLoaded()
        assertTrue(library.songs.none { it.title == "Romantic Piano Concerto" })
        val albumId = library.songs.first { it.title == "Andante" }.albumId
        val tracks = library.songsByAlbumId(albumId)
        assertEquals(listOf("Moderato", "Andante", "Scherzo"), tracks.map { it.title })
        assertEquals(listOf(12, 9, 9), tracks.map { it.durationSec })
        assertTrue(tracks.all { it.artist == "Piers Lane" && it.album == "Romantic Piano Concerto" && it.path == album.path })
        assertEquals(desktopFileUri(album.path) + "#t=12.000,21.493", tracks[1].streamUrl)
        assertEquals(1991, library.albums.single { it.id == albumId }.year)

        val reopened = library(music)
        reopened.ensureLoaded()
        assertEquals(tracks.map { it.id }, reopened.songsByAlbumId(albumId).map { it.id })
    }

    @Test fun indexIsReusedAndInvalidatedByFileChanges() = runBlocking {
        val ids = library(music).run { ensureLoaded(); songs.map { it.id }.toSet() }
        probes.set(0)
        val own = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val library = library(music, scope = own)
            library.ensureLoaded()
            own.coroutineContext.job.children.toList().joinAll()
            assertEquals(ids, library.songs.map { it.id }.toSet())
            assertEquals(0, probes.get())
            assertEquals(0, library.revision.value)

            write("Loose/untagged.wav", wav(seconds = 1))
            library.refresh()
            assertEquals(1, probes.get())
            assertEquals(1, library.revision.value)
            assertEquals(1, library.songs.single { it.suffix == "wav" }.durationSec)

            File(music, "Low Bits/01 b.flac").delete()
            library.refresh()
            assertEquals(3, library.songs.size)
            assertEquals(2, File(index, "covers").list()!!.size)
            File(music, "Low Bits/02 a.flac").delete()
            library.refresh()
            assertEquals(listOf(mp3Cover.toList()), File(index, "covers").listFiles()!!.map { it.readBytes().toList() })
            assertEquals(1, probes.get())
        } finally {
            own.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun unavailableFoldersKeepTheirTracksUntilRemovedFromSettings() = runBlocking {
        val extra = temp.newFolder("Extra")
        File(extra, "extra.wav").writeBytes(wav(seconds = 1))
        val library = library(music, extra)
        library.ensureLoaded()
        assertEquals(5, library.songs.size)
        val away = File(temp.root, "Extra-away")
        assertTrue(extra.renameTo(away))
        library.refresh()
        assertEquals(5, library.songs.size)
        val narrowed = library(music)
        narrowed.ensureLoaded()
        assertEquals(4, narrowed.songs.size)
    }

    // the folder a drive is mounted on stays behind without it
    @Test fun aFolderWithNothingInItKeepsItsTracksAndCovers() = runBlocking {
        val extra = temp.newFolder("Extra")
        val song = File(extra, "extra.flac").apply { writeBytes(taggedFlac(TestAssets.file("lowbits-24.flac").readBytes(), listOf("TITLE=Extra"), image(5, 5))) }
        val library = library(music, extra)
        library.ensureLoaded()
        assertEquals(5, library.songs.size)
        assertTrue(song.delete())
        library.refresh()
        assertEquals(5, library.songs.size)
        assertEquals(3, File(index, "covers").list()!!.size)

        File(extra, "notes.txt").writeText("the drive is there, the songs are gone")
        library.refresh()
        assertEquals(4, library.songs.size)
        assertEquals(2, File(index, "covers").list()!!.size)
    }

    @Test fun anEmptiedFolderLosesItsTracksWhereDrivesTakeTheirFolderAlong() = runBlocking {
        val old = temp.newFolder("Old")
        val song = File(old, "moved.wav").apply { writeBytes(wav(seconds = 1)) }
        val library = library(music, old, drivesLeaveFolders = false)
        library.ensureLoaded()
        assertEquals(5, library.songs.size)
        assertTrue(song.renameTo(File(music, "Loose/moved.wav")))
        library.refresh()
        assertEquals("listed once, at its new place", 5, library.songs.size)
        // the drive is away with its folder
        File(old, "another.wav").writeBytes(wav(seconds = 1))
        library.refresh()
        assertTrue(old.renameTo(File(temp.root, "Away")))
        library.refresh()
        assertEquals(6, library.songs.size)
    }

    @Test fun aMovedFileKeepsTheVersionPickedForItsRating() = runBlocking {
        val library = library(music)
        library.ensureLoaded()
        val everything = EverySource({ LocalBackend(library, LocalStore(temp.newFolder()), Session.local()) }, { emptyList() }, { null }, { null })
        val ratings = RatingCenter(temp.newFolder(), scope, FakeMusicBrainzLogin(), flowOf(ListenBrainzAccount()), { RatingMatch.Missing }, { _, _ -> null }, serverOf = everything::serverOf, device = library)
        fun first() = library.songs.single { it.title == "First" }
        val before = first()
        val picked = listOf(RatingKind.SONG, RatingKind.ALBUM).map { RatingTarget(it, "$it", "Picked", "Aurora") }
        fun known() = first().let { listOf(it.ratingSubject(), it.albumSubject()!!) }.map(ratings::known)
        first().let { listOf(it.ratingSubject(), it.albumSubject()!!) }.zip(picked).forEach { (subject, target) -> ratings.choose(subject, target) }
        assertTrue(File(music, "Low Bits").renameTo(File(music, "High Bits")))
        library.refresh()
        assertTrue(first().id != before.id)
        assertEquals(picked, known())
    }

    @Test fun aLinkToAnEmptiedFolderLosesItsTracksThereToo() = runBlocking {
        val far = temp.newFolder("Far")
        val song = File(far, "far.wav").apply { writeBytes(wav(seconds = 1)) }
        link(File(music, "Another Disk"), far)
        val library = library(music, drivesLeaveFolders = false)
        library.ensureLoaded()
        assertEquals(5, library.songs.size)
        assertTrue(song.delete())
        library.refresh()
        assertEquals(4, library.songs.size)
    }

    @Test fun aFolderThatCannotBeReadKeepsItsTracks() = runBlocking {
        val library = library(music)
        library.ensureLoaded()
        whileUnreadable(File(music, "Low Bits")) {
            File(music, "Loose/untagged.wav").delete()
            library.refresh()
        }
        assertEquals(setOf("First", "Second", "Gapless ü 音"), library.songs.map { it.title }.toSet())
        assertEquals(4, probes.get())
    }

    // a share that drops out during a scan is named by Path, which ends it with a backslash, and its songs are named by File
    @Test fun aNetworkShareIsTheFolderItsSongsAreIn() {
        assumeTrue(HostPlatform.isWindows)
        assertEquals(pathKey(File("\\\\nas\\Music\\song.mp3").parent), pathKey(Path.of("\\\\nas\\Music").toString()))
    }

    private suspend fun whileUnreadable(folder: File, block: suspend () -> Unit) {
        val rights = Files.getFileAttributeView(folder.toPath(), AclFileAttributeView::class.java)
        val before = rights?.acl
        if (rights == null) folder.setReadable(false)
        else rights.acl = listOf(AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(rights.owner)
            .setPermissions(AclEntryPermission.LIST_DIRECTORY).build()) + before!!
        try {
            assumeTrue(folder.list() == null)
            block()
        } finally {
            if (rights == null) folder.setReadable(true) else rights.acl = before
        }
    }

    @Test fun linkedFoldersAreReadLikeAnyOther() = runBlocking {
        val elsewhere = temp.newFolder("Elsewhere")
        File(elsewhere, "Far Away/far.wav").apply { parentFile.mkdirs(); writeBytes(wav(seconds = 1)) }
        val linked = File(temp.root, "Linked")
        link(linked, music)
        link(File(music, "Another Disk"), elsewhere)
        val library = library(linked)
        library.ensureLoaded()
        assertEquals(setOf("Aurora Artist/Aurora Album/01 gapless ü.mp3", "Low Bits/02 a.flac", "Low Bits/01 b.flac", "Loose/untagged.wav",
            "Another Disk/Far Away/far.wav"), library.songs.map { File(it.path).relativeTo(linked).invariantSeparatorsPath }.toSet())
    }

    @Test fun linksToWhatIsThereAnywayAddNothing() = runBlocking {
        val library = library(music)
        library.ensureLoaded()
        val ids = library.songs.map { it.id }.toSet()
        link(File(music, "Back Up"), music)
        link(File(music, "Aurora Artist/Further Up"), temp.root)
        link(File(music, "A Favourite"), File(music, "Low Bits"))
        library.refresh()
        assertEquals(ids, library.songs.map { it.id }.toSet())
        assertEquals(4, library.songs.size)
        assertEquals(1, library.revision.value)
    }

    @Test fun aLinkThatLeadsNowhereKeepsItsTracks() = runBlocking {
        val elsewhere = temp.newFolder("Elsewhere")
        File(elsewhere, "far.wav").writeBytes(wav(seconds = 1))
        link(File(music, "Another Disk"), elsewhere)
        val library = library(music)
        library.ensureLoaded()
        assertEquals(5, library.songs.size)
        assertTrue(elsewhere.renameTo(File(temp.root, "Elsewhere-away")))
        library.refresh()
        assertEquals(5, library.songs.size)
        assertTrue(elsewhere.mkdir())
        library.refresh()
        assertEquals(5, library.songs.size)

        File(elsewhere, "notes.txt").writeText("the drive is there, the song is gone")
        library.refresh()
        assertEquals(4, library.songs.size)
    }

    // windows shows it as a plain folder. lists of older versions hold the songs of both places
    @Test fun aJunctionAddedBesideItsFolderKeepsItsSongs() = runBlocking {
        assumeTrue(HostPlatform.isWindows)
        val other = File(temp.root, "Other Way")
        junction(other, music)
        for (folders in listOf(listOf(music, other), listOf(other, music), listOf(File(music, "Low Bits"), music, other))) {
            val library = library(*folders.toTypedArray())
            library.ensureLoaded()
            library.refresh()
            assertEquals(4, library.songs.count { File(it.path).startsWith(music) })
            assertEquals(4, library.songs.count { File(it.path).startsWith(other) })
            assertEquals(8, library.songs.map { it.id }.toSet().size)
        }
    }

    @Test fun junctionsThatLeadInCirclesAddNothing() = runBlocking {
        assumeTrue(HostPlatform.isWindows)
        val library = library(music)
        library.ensureLoaded()
        val ids = library.songs.map { it.id }.toSet()
        val (one, two) = listOf("One", "Two").map { File(temp.newFolder(it), "Songs") }
        junction(File(music, "Way Up"), music)
        junction(File(music, "Low Bits/Further Up"), temp.root)
        junction(File(music, "Low Bits/Itself"), File(music, "Low Bits"))
        library.refresh()
        assertEquals(ids, library.songs.map { it.id }.toSet())
        // each leads into the other
        junction(one, two.parentFile)
        junction(two, one.parentFile)
        File(one.parentFile, "one.wav").writeBytes(wav(seconds = 1))
        File(two.parentFile, "two.wav").writeBytes(wav(seconds = 1))
        val circle = library(one.parentFile)
        circle.ensureLoaded()
        assertEquals(setOf("one.wav", "Songs/two.wav"), circle.songs.map { File(it.path).relativeTo(one.parentFile).invariantSeparatorsPath }.toSet())
    }

    private fun junction(at: File, to: File) =
        assertEquals(0, ProcessBuilder("cmd", "/c", "mklink", "/J", at.path, to.path).start().waitFor())

    private fun link(at: File, to: File) =
        assumeTrue("this computer doesn't allow links", runCatching { Files.createSymbolicLink(at.toPath(), to.toPath()) }.isSuccess)

    @Test fun anIndexThatCannotBeSavedDoesNotCostTheSongs() = runBlocking {
        File(index, "index.json/taken").mkdirs()
        val library = library(music)
        library.ensureLoaded()
        assertEquals(4, library.songs.size)
        assertEquals(1, library.revision.value)
        library.ensureLoaded()
        assertEquals(4, probes.get())
    }

    @Test fun aFileThatNeedsMoreMemoryThanThereIsDoesNotCostTheOthers() = runBlocking {
        val library = FolderLibrary(index, folders = { listOf(music.path) }, fileUri = ::desktopFileUri, scope = scope, probe = { file, interrupt ->
            if (file.extension == "wav") throw OutOfMemoryError("picture") else FfmpegDecoder.probe(file, interrupt)
        })
        library.ensureLoaded()
        assertEquals(setOf("First", "Second", "Gapless ü 音"), library.songs.map { it.title }.toSet())
    }

    @Test fun aSongWithAnAbsurdlyBigPictureIsListedWithoutIt() = runBlocking {
        val big = temp.newFolder("Big")
        File(big, "big.mp3").writeBytes(taggedMp3(TestAssets.file("gapless.mp3").readBytes(), ByteArray(33 shl 20) { 1 }))
        val library = library(big)
        library.ensureLoaded()
        assertEquals("Gapless ü 音" to "", library.songs.single().let { it.title to it.artworkUrl })
    }

    @Test fun comingBackToTheWindowFindsNewFilesQuietly() = runBlocking {
        val library = library(music)
        library.refreshIfOlderThan(0) // nothing was opened that needs the folders
        assertEquals(0, probes.get())
        library.ensureLoaded()
        val saved = File(index, "index.json")
        assertTrue(saved.setLastModified(1_000_000))
        library.refreshIfOlderThan(0)
        assertEquals(1_000_000, saved.lastModified())
        assertEquals(1, library.revision.value)

        write("New/new.wav", wav(seconds = 1))
        library.refreshIfOlderThan(60_000)
        assertEquals(4, library.songs.size)
        val shown = CopyOnWriteArrayList<LibraryScan>()
        val watching = launch(Dispatchers.Unconfined) { library.scan.collect(shown::add) }
        library.refreshIfOlderThan(0)
        watching.cancel()
        assertEquals(listOf(LibraryScan()), shown)
        assertEquals(5, library.songs.size)
        assertEquals(2, library.revision.value)
        assertEquals(5, probes.get())
    }

    // a network drive that is switched off can take very long to answer
    @Test fun theCallersThreadNeverWaitsForAFolder() = runBlocking {
        val asked = CopyOnWriteArraySet<String>()
        val library = FolderLibrary(index, folders = { asked += Thread.currentThread().name; listOf(music.path) }, fileUri = ::desktopFileUri, scope = scope)
        Executors.newSingleThreadExecutor { Thread(it, "window") }.asCoroutineDispatcher().use { window ->
            withContext(window) { library.refresh() }
        }
        assertEquals(4, library.songs.size)
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.none { it.startsWith("window") })
    }

    @Test fun songsKeepTheirIdsAndOnesThatDifferOnlyInCapitalsGetTheirOwn() {
        val library = library(music)
        val alone = library.songIds(listOf("/music/live/intro.flac")).values.single()
        val both = library.songIds(listOf("/music/live/intro.flac", "/music/Live/Intro.flac"))
        assertEquals(alone, library.songIds(listOf("/music/Live/Intro.flac")).values.single())
        assertEquals(alone, both["/music/Live/Intro.flac"])
        assertEquals(2, both.values.toSet().size)
        assertEquals(both, library.songIds(both.keys.reversed()))
    }

    @Test fun aDiscImageIsAnAlbumOfItsTracks() = runBlocking {
        val folder = temp.newFolder("Discs")
        val frames = List(160) { ByteArray(9408) { 0x69 } }
        val image = File(folder, "Some disc #1.iso").apply { writeBytes(sacdImage(frames, listOf(DiscTrack(0, 80, "Première"), DiscTrack(80, 76, "Second", "Guest")), album = "Live", artist = "The Band")) }
        File(folder, "Some disc #1.cue").writeText("FILE \"Some disc #1.iso\" WAVE\n  TRACK 01 AUDIO\n    INDEX 01 00:00:00\n  TRACK 02 AUDIO\n    INDEX 01 00:01:00\n")
        File(folder, "backup.iso").writeBytes(ByteArray(2048 * 600))
        File(folder, "cover.jpg").writeBytes(ByteArray(10))
        val library = library(folder)
        library.ensureLoaded()
        val songs = library.songs.sortedBy { it.id }
        assertEquals(listOf("Première" to "The Band", "Second" to "Guest"), songs.map { it.title to it.artist })
        assertEquals(1, songs.map { it.albumId }.toSet().size)
        assertTrue(songs.all { it.album == "Live" && it.sampleRateHz == 2_822_400 && it.bitDepth == 1 && it.bitrateKbps == 5_644 && it.path == image.path })
        assertTrue(songs.all { it.artworkUrl == desktopFileUri(File(folder, "cover.jpg").path) })
        assertEquals(listOf(1, 1), songs.map { it.durationSec })
        assertEquals(2, library.albums.single().songCount)
        for ((song, title) in songs.zip(listOf("Première", "Second"))) openSong(song.streamUrl).use { assertEquals(title, it.tags.title) }
        // the same songs from what was saved, and after the image was written anew
        val again = library(folder)
        again.ensureLoaded()
        assertEquals(songs, again.songs.sortedBy { it.id })
        image.writeBytes(sacdImage(frames, listOf(DiscTrack(0, 160, "All of it"))))
        assertTrue(image.setLastModified(1_000_000))
        again.refresh()
        assertEquals("All of it" to songs[0].id, again.songs.single().let { it.title to it.id })
        assertEquals(0, probes.get())
    }

    @Test fun closeInterruptsProbesInFlightWithoutWritingAPartialIndex() = runBlocking {
        val started = CountDownLatch(1)
        val active = AtomicInteger()
        val library = FolderLibrary(index, folders = { listOf(music.path) }, fileUri = ::desktopFileUri, scope = scope, probe = { _, interrupt ->
            active.incrementAndGet()
            try {
                started.countDown()
                while (!interrupt.get()) Thread.sleep(5)
                throw DecoderInterruptedException()
            } finally {
                active.decrementAndGet()
            }
        })
        val scan = scope.async { library.ensureLoaded() }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        library.close()
        assertEquals(0, active.get())
        assertTrue(runCatching { scan.await() }.exceptionOrNull() is CancellationException)
        assertFalse(File(index, "index.json").exists())
        assertFalse(library.scan.value.running)
    }
}

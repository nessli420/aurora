package com.aurora.music.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

class BackupStoresTest {
    private val root = Files.createTempDirectory("aurora-backup-stores-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun clean() { scope.cancel(); root.deleteRecursively() }

    private inner class Install(name: String, val device: List<Song> = emptyList()) {
        val dir = File(root, name).apply { mkdirs() }
        val mixes = File(dir, "mixes").apply { mkdirs() }
        val settings = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "aurora_settings.preferences_pb") }, dir, dir)
        val local = LocalStore(dir)
        val history = PlayHistoryStore(dir)
        val guest = GuestLikes(dir)
        val choices = TrackChoices(dir)
        val points = ResumePoints(dir)
        // nothing has read the files on this device when a backup is started
        private val files = object : LocalCatalog by NoDeviceFiles {
            private var loaded = false
            override suspend fun ensureLoaded() { loaded = true }
            override val songs get() = if (loaded) device else emptyList()
            override fun song(id: String) = songs.firstOrNull { it.id == id }
        }
        val manager = BackupManager(settings, local, history, dir, dir, null, { files }) { listOf(guest, choices, points, SavedMixes(mixes)) }

        suspend fun export() = ByteArrayOutputStream().also { manager.exportArchive(1L, it).getOrThrow() }.toByteArray()
        suspend fun restore(backup: ByteArray) = manager.importArchive(backup.inputStream())
    }

    private fun song(id: String, title: String = "Title $id", seconds: Int = 200, path: String = "") = Song(id, title, "Artist", "Album", "", seconds, path = path)
    private val account = "a".repeat(64)
    private val mix = """{"version":1,"projects":[{"id":"m1","name":"Friday","clips":[]}]}"""

    @Test fun everythingAListenerMadeComesBack() = runBlocking {
        val old = Install("old")
        old.guest.add(ServerType.YOUTUBE_MUSIC, song("yt1"))
        val playlist = old.guest.createPlaylist(ServerType.APPLE_MUSIC, "Evening", listOf(song("am1")))
        old.choices.setMatch("key", MatchChoice("video"))
        old.choices.setHidden("playlist", "p1", "s1", true)
        old.points.record("podcast:https://example.invalid/" + "e".repeat(400), 754, 1800, now = 5)
        File(old.mixes, "$account.json").writeText(mix)

        val new = Install("new")
        new.restore(old.export()).getOrThrow()
        for (now in listOf(new.guest, GuestLikes(new.dir))) {
            assertEquals(listOf("yt1"), now.of(ServerType.YOUTUBE_MUSIC).map { it.id })
            assertEquals(listOf("am1"), now.playlist(ServerType.APPLE_MUSIC, playlist)!!.songs!!.map { it.id })
        }
        for (now in listOf(new.choices, TrackChoices(new.dir))) {
            assertEquals("video", now.matchFor("key")?.videoId)
            assertTrue(now.isHidden("playlist", "p1", "s1"))
        }
        for (now in listOf(new.points, ResumePoints(new.dir))) assertEquals(754, now.positionSec("podcast:https://example.invalid/" + "e".repeat(400)))
        assertEquals(mix, File(new.mixes, "$account.json").readText())
    }

    @Test fun whatABackupDoesNotHaveStays() = runBlocking {
        val here = Install("here")
        here.guest.add(ServerType.SOUNDCLOUD, song("sc1"))
        here.choices.setMatch("key", MatchChoice("video"))
        here.points.record("podcast:1", 754, 1800, now = 50)
        File(here.mixes, "$account.json").writeText(mix)
        fun check() {
            assertEquals(listOf("sc1"), here.guest.of(ServerType.SOUNDCLOUD).map { it.id })
            assertEquals("video", here.choices.matchFor("key")?.videoId)
            assertEquals(754, here.points.positionSec("podcast:1"))
            assertEquals(mix, File(here.mixes, "$account.json").readText())
        }
        // made before these stores were part of a backup
        here.restore(Gson().toJson(AuroraBackup(localStore = """{"likedIds":["1"]}""")).toByteArray()).getOrThrow()
        assertEquals(setOf("1"), here.local.likedIds())
        check()
        // an older place, another account's mixes and other choices take nothing away
        val other = Install("other")
        other.guest.add(ServerType.YOUTUBE_MUSIC, song("yt1"))
        other.choices.setMatch("other", MatchChoice("second"))
        other.points.record("podcast:1", 60, 1800, now = 7)
        File(other.mixes, "${"b".repeat(64)}.json").writeText(mix)
        here.restore(other.export()).getOrThrow()
        check()
        assertEquals(listOf("yt1"), here.guest.of(ServerType.YOUTUBE_MUSIC).map { it.id })
        assertEquals("second", here.choices.matchFor("other")?.videoId)
        assertEquals(2, here.mixes.list()!!.size)
    }

    @Test fun aPartThatCannotBeReadLeavesEverythingAsItWas() = runBlocking {
        val here = Install("here")
        here.local.setLiked("mine", true)
        here.guest.add(ServerType.SOUNDCLOUD, song("sc1"))
        here.choices.setMatch("key", MatchChoice("video"))
        here.points.record("podcast:1", 754, 1800)
        File(here.mixes, "$account.json").writeText(mix)
        val parts = linkedMapOf(
            "guest_likes" to """{"songs":{"SOUNDCLOUD":[{"id":"x"}],"YOUTUBE_MUSIC":[{"id":"y"}]}}""",
            "track_choices" to """{"matches":{"key":{"videoId":"wrong"}}}""",
            "resume_points" to """{"podcast:1":{"positionSec":1,"savedAtMs":99999999999999}}""",
            "mixes" to """{"$account":{"projects":[]},"../../outside":{"projects":[]}}""",
        )
        val backup = AuroraBackup(localStore = """{"likedIds":["1"]}""", playHistory = listOf(PlayEvent("1", "t", "a", "b", "", "", "", 1, 2)), parts = parts)
        assertTrue(here.restore(Gson().toJson(backup).toByteArray()).isFailure)
        assertEquals(setOf("mine"), here.local.likedIds())
        assertTrue(here.history.snapshot().isEmpty())
        assertEquals(listOf("sc1"), here.guest.of(ServerType.SOUNDCLOUD).map { it.id })
        assertTrue(here.guest.of(ServerType.YOUTUBE_MUSIC).isEmpty())
        assertEquals("video", here.choices.matchFor("key")?.videoId)
        assertEquals(754, here.points.positionSec("podcast:1"))
        assertEquals(mix, File(here.mixes, "$account.json").readText())
        assertFalse(File(root.parentFile, "outside.json").exists())
        // a song with nothing but an id is still one the app can show
        here.restore(Gson().toJson(backup.copy(parts = parts - "mixes")).toByteArray()).getOrThrow()
        assertEquals("", here.guest.of(ServerType.YOUTUBE_MUSIC).single().title)
    }

    @Test fun numbersOfThisDevicesFilesStayOutWhereTheyWouldMeanOthers() = runBlocking {
        val here = Install("here", listOf(song("12", seconds = 3600), song("13")))
        here.points.record("12", 754, 3600)
        here.points.record("13", 754, 3600)
        here.points.record("local-1", 754, 3600)
        here.choices.setHidden("playlist", "${LOCAL_PLAYLIST_PREFIX}1", "13", true)
        here.choices.setHidden("playlist", "${LOCAL_PLAYLIST_PREFIX}1", "server", true)
        here.choices.setHidden("playlist", "p1", "13", true)
        val new = Install("new")
        new.restore(here.export()).getOrThrow()
        assertNull(new.points.positionSec("12"))
        assertNull(new.points.positionSec("local-1"))
        // a server's book: the file with that number is far too short to have a place
        assertEquals(754, new.points.positionSec("13"))
        assertEquals(setOf("server"), new.choices.hiddenIn("playlist", "${LOCAL_PLAYLIST_PREFIX}1"))
        assertEquals(setOf("13"), new.choices.hiddenIn("playlist", "p1"))
    }

    @Test fun aBackupSaysWhichFilesWereLiked() = runBlocking {
        val here = Install("here", listOf(song("12", "A", path = "/Music/A.flac")))
        here.local.setLiked("12", true)
        val new = Install("new", listOf(song("12", "B", path = "/Music/B.flac"), song("40", "A", path = "/Sdcard/A.flac")))
        new.restore(here.export()).getOrThrow()
        new.local.follow(object : LocalCatalog by NoDeviceFiles { override val songs = new.device })
        assertEquals(setOf("40"), new.local.likedIds())
    }

    @Test fun convolutionThatIsOnWithoutAnImpulseResponseDoesNotStopABackup() = runBlocking {
        val here = Install("here")
        val rack = ProcessingRack(enabled = true, nodes = listOf(ProcessingRackNode(UUID.randomUUID().toString(), "FIR", RackNodeKind.CONVOLUTION)))
        here.settings.importPrefs(PrefsBackup(strings = mapOf(ProcessingRackCodec.PREFERENCE_KEY to ProcessingRackCodec.encode(rack)),
            booleans = mapOf("dsp_conv_enabled" to true, "dsp_enabled" to true)))
        val new = Install("new")
        new.restore(here.export()).getOrThrow()
        val prefs = new.settings.exportPrefs()
        assertEquals(false, prefs.booleans["dsp_conv_enabled"])
        assertEquals(true, prefs.booleans["dsp_enabled"])
        val node = ProcessingRackCodec.decode(prefs.strings.getValue(ProcessingRackCodec.PREFERENCE_KEY)).getOrThrow().nodes.single()
        assertTrue(node.bypass)
        // the device itself keeps the switch as it was
        assertEquals(true, here.settings.exportPrefs().booleans["dsp_conv_enabled"])
    }

    @Test fun anExportGoesOnWhenItsPageIsLeft() = runBlocking {
        val manager = Install("here").manager
        val page = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val writer = CompletableDeferred<Unit>()
        val outcome = CompletableDeferred<Result<String>>()
        val started = CompletableDeferred<Unit>()
        page.launch { manager.start({ started.complete(Unit); writer.await(); "saved" }) { outcome.complete(it) } }
        withTimeout(5_000) { started.await() }
        assertTrue(manager.busy.value)
        page.cancel()
        // a second tap doesn't start another one meanwhile
        manager.start({ error("twice") }) { outcome.complete(Result.failure(IllegalStateException())) }
        writer.complete(Unit)
        assertEquals("saved", withTimeout(5_000) { outcome.await() }.getOrThrow())
        withTimeout(5_000) { manager.busy.first { !it } }
        val failed = CompletableDeferred<Result<Unit>>()
        manager.start({ throw IOException("full") }) { failed.complete(it) }
        assertEquals("full", withTimeout(5_000) { failed.await() }.exceptionOrNull()?.message)
    }

    @Test fun runningOutOfMemoryIsToldLikeAnyOtherFailure() = runBlocking {
        val manager = Install("here").manager
        val outcome = CompletableDeferred<Result<Any>>()
        manager.start({ throw OutOfMemoryError("Failed to allocate") }) { outcome.complete(it) }
        // without the system's own words, so the page takes its own
        assertNull(withTimeout(5_000) { outcome.await() }.exceptionOrNull()!!.message)
        assertFalse(manager.busy.value)
    }

    @Test fun aRestoreThatRunsOutOfMemoryLeavesEverythingAsItWas() = runBlocking {
        val here = Install("here")
        here.local.setLiked("mine", true)
        val tooBig = object : BackupPart {
            override val backupName = "big"
            override fun exportBackup(device: LocalCatalog?): String? = null
            override fun restoreBackup(json: String): () -> Boolean = throw OutOfMemoryError("Failed to allocate")
        }
        val manager = BackupManager(here.settings, here.local, here.history, here.dir, here.dir) { listOf(tooBig) }
        val backup = Gson().toJson(AuroraBackup(localStore = """{"likedIds":["1"]}""", parts = mapOf("big" to "{}")))
        assertTrue(runCatching { manager.importArchive(backup.toByteArray().inputStream()).getOrThrow() }.isFailure)
        assertEquals(setOf("mine"), here.local.likedIds())
    }
}

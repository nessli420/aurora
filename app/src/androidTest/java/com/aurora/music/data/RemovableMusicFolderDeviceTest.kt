package com.aurora.music.data

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.Player
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.aurora.music.AuroraApplication
import com.aurora.music.model.Song
import com.aurora.music.playback.PrecisionPlaybackDeviceTest
import com.aurora.music.playback.songMediaItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@SdkSuppress(minSdkVersion = 33)
class RemovableMusicFolderDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.uiAutomation
    private val fixture = PrecisionPlaybackDeviceTest()

    @Test fun pickedSdFolderPlaysNestedFlacWithoutAMediaStoreRow() {
        val candidate = context.getSystemService(StorageManager::class.java).storageVolumes.firstOrNull {
            it.isRemovable && it.state == Environment.MEDIA_MOUNTED && it.directory != null && it.uuid != null
        }
        assumeTrue("A mounted removable volume is required", candidate != null)
        val card = requireNotNull(candidate)
        val token = UUID.randomUUID().toString()
        val name = "aurora-sd-$token"
        val parent = File(card.directory, "Music/$name").absolutePath
        val folder = "$parent/Selected"
        val track = "track-$token.flac"
        val addedTrack = "added-$token.flac"
        val album = "$folder/Album"
        val excluded = "$folder/Excluded"
        val docId = "${card.uuid}:Music/$name/Selected"
        val container = (context.applicationContext as AuroraApplication).container
        val settings = container.settingsStore
        val prefs = runBlocking { settings.exportPrefs() }
        val oldSession = runBlocking { settings.session.first() }
        val session = Session(name, "SD card fixture", "", "local", ServerType.LOCAL)
        fun tracks() = runBlocking { container.repository.librarySongs() }.filter { it.path.contains(name) ||
            Uri.parse(it.streamUrl).lastPathSegment?.contains(name) == true }
        var grant: Uri? = null
        try {
            // FUSE sees these ordinary files, while the parent marker keeps them out of MediaStore.
            shell("mkdir -p $album $excluded")
            shell("touch $parent/.nomedia")
            writeFlac("$album/$track")
            writeFlac("$excluded/skip-$track")
            assertUnindexed(track)
            runBlocking {
                settings.setUnifiedLibrary(false)
                // An account upgraded from v4 can have the path but no saved SAF grant.
                settings.setLocalFolders(setOf(folder))
                settings.setLocalExcludedFolders(emptySet())
                container.applySession(session)
                container.rescanLocalLibrary(folder = folder, force = true)
            }
            android.util.Log.i("AuroraSdTest", "Songs visible with the legacy path before re-selection: ${tracks().size}")
            assertUnindexed(track)
            fixture.keepTargetForegroundForAudioFocus()
            val tree = pickTree(docId)
            grant = tree
            fun retained() = context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
            runBlocking {
                settings.setLocalExcludedFolders(setOf(excluded))
                // This is the production folder picker's result handler.
                container.addMusicFolder(tree)
                assertEquals(setOf(tree.toString()), settings.localFolders.first())
            }
            assertTrue("The selection retains read permission", retained())
            fixture.await("the local account picks up its newly granted folder") { tracks().isNotEmpty() }
            val songs = tracks()
            assertEquals("Only the included FLAC should appear in the local account", 1, songs.size)
            val report = runBlocking { container.localLibrary.scanReport() }
            assertTrue(report.contains("Selected folders with persisted read access: 1"))
            assertTrue(report.contains("Audio files supplied by SAF: 1"))
            assertTrue("The test report should omit filenames and paths", !report.contains(name))
            val song = songs.single()
            assertEquals("flac", song.suffix)
            assertTrue("FLAC duration read from the document", song.durationSec >= 2)
            val uri = Uri.parse(song.streamUrl)
            assertEquals("$docId/Album/$track", DocumentsContract.getDocumentId(uri))
            assertUnindexed(track)
            var childQueries = 0
            var unreadableDirectory: String? = null
            val counted = interceptFolderListings { directory ->
                childQueries++
                directory != unreadableDirectory
            }
            fun newSession() = LocalLibrary(counted, foldersProvider = { setOf(tree.toString()) to setOf(excluded) })
            writeFlac("$album/$addedTrack")
            assertUnindexed(addedTrack)
            val reopened = newSession()
            runBlocking { reopened.ensureLoaded() }
            assertEquals("A new session must not traverse an already indexed SD card", 0, childQueries)
            val restoredSong = reopened.songs.single { it.path.contains(name) }
            assertEquals("Reopening preserves local metadata and the playable URI",
                container.localLibrary.songs.single { it.id == song.id }, restoredSong)
            runBlocking { reopened.rescan(full = true) }
            assertTrue("An explicit rescan must list the selected tree", childQueries > 0)
            val indexed = reopened.songs.filter { it.path.contains(name) }.associateBy { it.path.substringAfterLast('/') }
            assertEquals(setOf(track, addedTrack), indexed.keys)
            assertEquals(song.id, indexed.getValue(track).id)
            val afterRescan = newSession()
            childQueries = 0
            runBlocking { afterRescan.ensureLoaded() }
            assertEquals("An explicit rescan updates the saved index", indexed.values.toSet(), afterRescan.songs.filter { it.path.contains(name) }.toSet())
            assertEquals(0, childQueries)
            unreadableDirectory = "$docId/Album"
            runBlocking { afterRescan.refresh() }
            assertTrue("The failing refresh attempted to list the tree", childQueries > 0)
            unreadableDirectory = null
            childQueries = 0
            val afterFailure = newSession()
            runBlocking { afterFailure.ensureLoaded() }
            assertEquals("A partial listing must not replace the last complete index", indexed.values.toSet(),
                afterFailure.songs.filter { it.path.contains(name) }.toSet())
            assertEquals(0, childQueries)
            fixture.withProcessingFixture(0) { controller, _ ->
                val started = System.nanoTime()
                fixture.main {
                    controller.setMediaItem(songMediaItem(restoredSong, container.repository))
                    controller.repeatMode = Player.REPEAT_MODE_ONE
                    controller.prepare()
                    controller.play()
                }
                fixture.await("non-silent FLAC decoded from the removable document", controller) {
                    fixture.main { controller.isPlaying && controller.currentMediaItem?.mediaId == song.id } &&
                        container.signalPath.value.measurements?.after?.let { it.measuredAtNanos > started && it.leftRms > 0.000001 } == true
                }
            }
            // The persisted grant also survives a missing root (for example, an ejected card).
            val unavailable = "$parent/Unavailable"
            shell("mv $folder $unavailable")
            try {
                val missing = newSession()
                runBlocking { missing.ensureLoaded() }
                assertTrue(missing.songs.none { it.path.contains(name) })
            } finally {
                shell("mv $unavailable $folder")
            }
            val availableAgain = newSession()
            runBlocking { availableAgain.ensureLoaded() }
            assertEquals(indexed.values.toSet(), availableAgain.songs.filter { it.path.contains(name) }.toSet())
            assertEquals("A temporarily unavailable tree keeps its saved index", 0, childQueries)
            val added = indexed.getValue(addedTrack)
            val mediaRow = added.copy(id = "12345",
                streamUrl = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "12345").toString())
            suspend fun suppliedByTree(vararg indexedSongs: Song) = GrantedMusicScanner(counted).songs(
                listOf(tree.toString()), listOf(excluded), indexedSongs.toList(), rescan = false, dsdStamps = mutableMapOf(),
            ).songs
            runBlocking {
                assertFalse("MediaStore takes ownership of an indexed document", suppliedByTree(mediaRow).any { it.id == added.id })
                assertEquals("The SAF track becomes playable again when only its MediaStore row disappears",
                    added.streamUrl, suppliedByTree().single { it.id == added.id }.streamUrl)
                assertFalse(suppliedByTree(mediaRow).any { it.id == added.id })
                shell("rm -f $album/$addedTrack")
                assertFalse("Deleting the file and its MediaStore row must not revive a cached song", suppliedByTree().any { it.id == added.id })
                assertEquals("Handoffs check an individual document without walking the tree", 0, childQueries)
            }
            runBlocking {
                // No time for reading tags: the known song shows, the new file waits and the next scan goes on without listing again.
                val scanner = GrantedMusicScanner(counted)
                suspend fun songs(rescan: Boolean, readFor: Long) =
                    scanner.songs(listOf(tree.toString()), listOf(excluded), emptyList(), rescan, dsdStamps = mutableMapOf(), readFor = readFor)
                // moving the folder can shift the times of its files by some milliseconds
                songs(rescan = true, readFor = Long.MAX_VALUE)
                writeFlac("$album/$addedTrack")
                val quick = songs(rescan = true, readFor = -1)
                assertEquals(listOf(song.id), quick.songs.map { it.id })
                assertEquals(1, quick.unread)
                childQueries = 0
                val rest = songs(rescan = false, readFor = Long.MAX_VALUE)
                assertEquals(setOf(track, addedTrack), rest.songs.mapTo(hashSetOf()) { it.path.substringAfterLast('/') })
                assertEquals(0, rest.unread)
                assertEquals(0, childQueries)
            }
            runBlocking {
                // Keep any pre-existing animated-cover selection and its Android grant intact.
                if (settings.animatedCoversFolder.first().isEmpty()) {
                    container.folderGrants.setCover(tree)
                    container.folderGrants.removeMusic(tree.toString())
                    assertTrue("Animated covers still use this grant", retained())
                    container.folderGrants.setCover(null)
                    assertFalse("The last user of the tree releases the grant", retained())
                    val revoked = newSession()
                    revoked.ensureLoaded()
                    assertTrue("Revoking the grant hides cached tracks", revoked.songs.none { it.path.contains(name) })
                }
            }
        } finally {
            fixture.removeFixturesAndFinishActivity()
            runBlocking {
                if (oldSession == null) container.signOut() else container.applySession(oldSession)
                settings.removeSavedSession(session)
                settings.restoreBackupPrefs(prefs).getOrThrow()
            }
            grant?.takeIf { tree -> context.contentResolver.persistedUriPermissions.any { it.uri == tree } }?.let {
                context.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            shell("rm -f $album/$track $album/$addedTrack $excluded/skip-$track $parent/.nomedia")
            shell("rmdir $album $excluded $folder $parent")
        }
    }

    private fun interceptFolderListings(canList: (String) -> Boolean): ContextWrapper {
        val real = context.contentResolver
        val resolver = ContentResolver.wrap(object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = real.getType(uri)
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
                if (uri.authority == "com.android.externalstorage.documents" && uri.lastPathSegment == "children" &&
                    !canList(DocumentsContract.getDocumentId(uri))) return null
                return real.query(uri, projection, selection, selectionArgs, sortOrder)
            }
            override fun openFile(uri: Uri, mode: String) = real.openFileDescriptor(uri, mode)
            override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
        })
        return object : ContextWrapper(context) { override fun getContentResolver() = resolver }
    }

    private fun assertUnindexed(name: String) {
        // Verify absence as shell, independently of Aurora's own audio permission.
        automation.adoptShellPermissionIdentity(android.Manifest.permission.READ_MEDIA_AUDIO)
        try {
            context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf("_id"),
                "_display_name = ?", arrayOf(name), null)!!.use { assertEquals("MediaStore fixture", 0, it.count) }
        } finally { automation.dropShellPermissionIdentity() }
    }

    private fun pickTree(docId: String): Uri {
        val result = CompletableFuture<Uri?>()
        val launcher = fixture.main {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single() as ComponentActivity
            activity.activityResultRegistry.register("sd-folder-fixture", ActivityResultContracts.OpenDocumentTree()) { result.complete(it) }
                .also { it.launch(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", docId)) }
        }
        try {
            clickSystemButton("Use this folder")
            clickSystemButton("Allow")
            return requireNotNull(result.get(10, TimeUnit.SECONDS)).also {
                assertEquals("Folder returned by DocumentsUI", docId, DocumentsContract.getTreeDocumentId(it))
            }
        } finally { fixture.main { launcher.unregister() } }
    }

    private fun clickSystemButton(label: String) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            val button = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.firstOrNull {
                it.isVisibleToUser && it.isEnabled && it.text?.toString()?.equals(label, ignoreCase = true) == true
            }
            if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("System folder picker did not show $label")
    }

    private fun writeFlac(path: String) {
        val (read, write) = automation.executeShellCommandRw("dd of=$path bs=65536")
        ParcelFileDescriptor.AutoCloseInputStream(read).use { output ->
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { target ->
                instrumentation.context.assets.open("gapless/whole.flac").use { it.copyTo(target) }
            }
            output.readBytes()
        }
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
        .use { it.readBytes() }
}

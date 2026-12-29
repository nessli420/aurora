package com.aurora.music.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aurora.music.playback.engine.OutputRatePolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Source
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files

class SettingsFileTest {
    private val directory = Files.createTempDirectory("aurora-settings-file-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File(directory, "aurora_settings.preferences_pb")
    private val theme = stringPreferencesKey("theme")
    private val disk = Disk()
    private var told = 0

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    private class Disk : ForwardingFileSystem(FileSystem.SYSTEM) {
        val calls = mutableListOf<String>()
        @Volatile var full = false
        @Volatile var inUse = false
        @Volatile var shut = false
        @Volatile var onSync = {}

        override fun source(file: Path): Source {
            if (shut) throw FileNotFoundException("$file (The process cannot access the file)")
            return super.source(file)
        }

        override fun atomicMove(source: Path, target: Path) {
            if (inUse) throw AccessDeniedException("$target")
            super.atomicMove(source, target)
        }

        override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
            if (full) throw IOException("There is not enough space on the disk")
            val handle = super.openReadWrite(file, mustCreate, mustExist)
            return object : FileHandle(true) {
                override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) = handle.read(fileOffset, array, arrayOffset, byteCount)
                override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) {
                    calls += "write"
                    handle.write(fileOffset, array, arrayOffset, byteCount)
                }
                override fun protectedFlush() { calls += "sync"; onSync(); handle.flush() }
                override fun protectedResize(size: Long) = handle.resize(size)
                override fun protectedSize() = handle.size()
                override fun protectedClose() = handle.close()
            }
        }
    }

    @Test fun aDamagedFileIsKeptAsACopyAndTheSettingsStartOver() = runBlocking {
        file.writeBytes(ByteArray(400))
        val first = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = settingsDataStore(file, first)
        assertEquals(emptyPreferences(), store.data.first())
        assertArrayEquals(ByteArray(400), File(file.path + ".corrupt").readBytes())
        store.edit { it[theme] = "dark" }
        first.coroutineContext.job.cancelAndJoin()
        assertEquals("dark", settingsDataStore(file, scope).data.first()[theme])
    }

    // the first save lands between the reader's two looks at the disk
    @Test fun aFileThatAppearsWhileItIsLookedForIsRead() = runBlocking {
        val first = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        settingsDataStore(file, first).edit { it[theme] = "dark" }
        first.coroutineContext.job.cancelAndJoin()
        val saved = file.readBytes()
        assertTrue(file.delete())
        val late = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun source(file: Path): Source = try { super.source(file) } catch (e: FileNotFoundException) {
                file.toFile().writeBytes(saved)
                throw e
            }
        }
        assertEquals("dark", settingsDataStore(file, scope, late).data.first()[theme])
    }

    @Test fun aFileThatWouldNotOpenIsNotTakenForAnEmptyOne() {
        file.writeBytes(byteArrayOf())
        val held = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun source(file: Path): Source = throw FileNotFoundException("$file (The process cannot access the file)")
        }
        assertThrows(FileNotFoundException::class.java) { runBlocking { settingsDataStore(file, scope, held).data.first() } }
    }

    @Test fun earlierCopiesAreNeverReplaced() {
        keepCopy(file, "corrupt", byteArrayOf(1))
        keepCopy(file, "corrupt", byteArrayOf(1))
        keepCopy(file, "corrupt", byteArrayOf(2))
        assertEquals(listOf(file.name + ".corrupt", file.name + ".corrupt-2"), directory.list()!!.sorted())
        assertArrayEquals(byteArrayOf(1), File(file.path + ".corrupt").readBytes())
    }

    @Test fun theContentIsWrittenBeforeTheFileIsSynced() = runBlocking {
        settingsDataStore(file, scope, disk).edit { it[theme] = "dark" }
        assertEquals(listOf("write", "sync"), disk.calls)
    }

    // the first save and a later one, each with a listener that reads before the save is on the disk
    @Test fun aListenerThatStartsDuringASaveSeesTheSave() = runBlocking {
        val store = settingsDataStore(file, scope, disk)
        for (value in listOf("dark", "light")) {
            val seen = MutableStateFlow(emptyList<String?>())
            disk.onSync = {
                scope.launch { store.data.collect { settings -> seen.update { it + settings[theme] } } }
                runBlocking { seen.first { it.isNotEmpty() } }
            }
            store.edit { it[theme] = value }
            withTimeoutOrNull(5_000) { seen.first { it.last() == value } }
            assertEquals(value, seen.value.last())
        }
    }

    // datastore shows a save before it replaces the file, which windows can refuse
    @Test fun aSaveThatDidNotReachTheFileIsNotShown() = runBlocking {
        val store = settingsDataStore(file, scope, disk)
        store.edit { it[theme] = "dark" }
        val seen = MutableStateFlow(emptyList<String?>())
        scope.launch { store.data.collect { settings -> seen.update { it + settings[theme] } } }
        seen.first { it.isNotEmpty() }
        disk.inUse = true
        assertThrows(IOException::class.java) { runBlocking { store.edit { it[theme] = "light" } } }
        assertEquals("dark", store.data.first()[theme])
        disk.inUse = false
        store.edit { it[theme] = "system" }
        withTimeoutOrNull(5_000) { seen.first { it.last() == "system" } }
        assertEquals(listOf("dark", "system"), seen.value)
    }

    // another program can shut the file before a save reads it, or between that and replacing it
    @Test fun aFileThatIsShutDuringASaveCostsOnlyThatSave() = runBlocking {
        val store = SettingsStore(settingsDataStore(file, scope, disk), directory, directory) { told++ }
        store.setWhatsNewSeen("1")
        val seen = MutableStateFlow(emptyList<String?>())
        val listener = scope.launch { store.whatsNewSeen.collect { value -> seen.update { it + value } } }
        seen.first { it.isNotEmpty() }
        for (readFirst in listOf(false, true)) {
            fun shut() { disk.shut = true; disk.inUse = true }
            if (readFirst) disk.onSync = ::shut else shut()
            store.setWhatsNewSeen("2")
            assertEquals("1", store.whatsNewSeen.first())
            disk.onSync = {}; disk.shut = false; disk.inUse = false
        }
        store.setWhatsNewSeen("3")
        withTimeoutOrNull(5_000) { seen.first { it.last() == "3" } }
        assertEquals(listOf("1", "3"), seen.value)
        assertTrue(listener.isActive)
        assertEquals(1, told)
    }

    @Test fun aFullDiskKeepsTheOldSettingAndTellsTheListenerOnce() = runBlocking {
        val store = SettingsStore(settingsDataStore(file, scope, disk), directory, directory) { told++ }
        store.setWhatsNewSeen("1")
        disk.full = true
        store.setWhatsNewSeen("2")
        store.setWhatsNewSeen("3")
        assertEquals("1", store.whatsNewSeen.first())
        assertEquals(1, told)
        disk.full = false
        store.setWhatsNewSeen("4")
        assertEquals("4", store.whatsNewSeen.first())
    }

    @Test fun savesThatReportTheirOwnFailureStillDo() = runBlocking {
        val store = SettingsStore(settingsDataStore(file, scope, disk), directory, directory) { told++ }
        disk.full = true
        assertTrue(store.restoreBackupPrefs(PrefsBackup(strings = mapOf("whats_new" to "1"))).isFailure)
        assertTrue(store.saveProcessingPreset("Evening").isFailure)
        assertTrue(store.migrateProcessingRack().isFailure)
        assertTrue(store.setOutputRatePolicy(OutputRatePolicy(fixedRate = 44_100)).isFailure)
        assertThrows(IOException::class.java) { runBlocking { store.setLocalProfile(LocalProfile(name = "Mara")) } }
        assertThrows(IOException::class.java) { runBlocking { store.setMusicBrainzTry("an-id" to "a-secret") } }
        assertEquals(0, told)
    }

    @Test fun anErrorInsideTheChangeIsNotTakenForAFullDisk() {
        val store = settingsDataStore(file, scope, disk).keepingOldValues { told++ }
        assertThrows(IOException::class.java) { runBlocking { store.edit { throw IOException("The cover could not be copied") } } }
        assertEquals(0, told)
    }
}

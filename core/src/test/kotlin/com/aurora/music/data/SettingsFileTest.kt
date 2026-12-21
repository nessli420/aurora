package com.aurora.music.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SettingsFileTest {
    private val directory = Files.createTempDirectory("aurora-settings-file-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File(directory, "aurora_settings.preferences_pb")
    private val theme = stringPreferencesKey("theme")
    private val disk = Disk()

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    private class Disk : ForwardingFileSystem(FileSystem.SYSTEM) {
        val calls = mutableListOf<String>()

        override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
            val handle = super.openReadWrite(file, mustCreate, mustExist)
            return object : FileHandle(true) {
                override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) = handle.read(fileOffset, array, arrayOffset, byteCount)
                override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) {
                    calls += "write"
                    handle.write(fileOffset, array, arrayOffset, byteCount)
                }
                override fun protectedFlush() { calls += "sync"; handle.flush() }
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
}

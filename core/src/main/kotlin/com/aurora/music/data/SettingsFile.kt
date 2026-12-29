package com.aurora.music.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.InterProcessCoordinator
import androidx.datastore.core.Storage
import androidx.datastore.core.StorageConnection
import androidx.datastore.core.WriteScope
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import okio.Buffer
import okio.BufferedSink
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Source
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

private const val TAG = "SettingsFile"

// a damaged file would end the app at every start, so it is copied aside and the settings start over
fun settingsDataStore(
    file: File,
    scope: CoroutineScope,
    fileSystem: FileSystem = FileSystem.SYSTEM,
    serializer: OkioSerializer<Preferences> = SyncedPreferencesSerializer,
): DataStore<Preferences> = PreferenceDataStoreFactory.create(
    SavedBeforeShown(OkioStorage(NewFileIsEmpty(fileSystem), serializer) { file.absoluteFile.toOkioPath() }),
    ReplaceFileCorruptionHandler { damage ->
        AppLog.w(TAG, "${file.name} is damaged, its settings start over", damage)
        runCatching { keepCopy(file, "corrupt", file.readBytes()) }
        emptyPreferences()
    },
    scope = scope,
)

// datastore fails when the file of the very first save appears just after it was found missing
private class NewFileIsEmpty(fileSystem: FileSystem) : ForwardingFileSystem(fileSystem) {
    override fun source(file: Path): Source = openedOrNew(file) ?: super.source(file)

    // null for a file that is there and would not open, which must never be taken for an empty one
    private fun openedOrNew(file: Path): Source? = try {
        super.source(file)
    } catch (e: FileNotFoundException) {
        if (exists(file)) null else Buffer()
    }
}

// datastore counts and shows a save before it replaces the file, so a listener could miss one and one that failed looked saved
private class SavedBeforeShown(private val storage: Storage<Preferences>) : Storage<Preferences> {
    override fun createConnection(): StorageConnection<Preferences> = Connection(storage.createConnection())

    private class Connection(private val file: StorageConnection<Preferences>) : StorageConnection<Preferences> by file {
        private val saves = file.coordinator
        override val coordinator = object : InterProcessCoordinator by saves {
            override suspend fun incrementAndGetVersion(): Int = saves.getVersion() + 1
        }

        override suspend fun writeScope(block: suspend WriteScope<Preferences>.() -> Unit) = block(object : WriteScope<Preferences> {
            override suspend fun readData(): Preferences = file.readScope { readData() }
            override suspend fun writeData(value: Preferences) {
                file.writeScope { writeData(value) }
                saves.incrementAndGetVersion()
            }
            override fun close() = Unit
        })
    }
}

object SyncedPreferencesSerializer : OkioSerializer<Preferences> by PreferencesSerializer {
    override suspend fun writeTo(t: Preferences, sink: BufferedSink) {
        PreferencesSerializer.writeTo(t, sink)
        // datastore syncs the file before it empties this buffer, so a power cut could leave the file without content
        sink.emit()
    }
}

fun settingsCopies(file: File, kind: String): List<File> = List(9) { File("${file.path}.$kind" + if (it == 0) "" else "-${it + 1}") }

// an earlier copy is never replaced, and the same content is kept once
fun keepCopy(file: File, kind: String, bytes: ByteArray) {
    val copies = settingsCopies(file, kind)
    if (copies.any { it.isFile && it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }) return
    val copy = copies.firstOrNull { !it.exists() } ?: return
    try {
        FileOutputStream(copy).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    } catch (e: IOException) {
        copy.delete()
        throw e
    }
}

// most settings are saved from a click with nobody to catch a full disk, which ended the app.
// here the old value stays and the listener is told; whoever reports a failure itself uses the store underneath
fun DataStore<Preferences>.keepingOldValues(onNotSaved: () -> Unit): DataStore<Preferences> = ForgivingDataStore(this, onNotSaved)

private class ForgivingDataStore(private val store: DataStore<Preferences>, private val onNotSaved: () -> Unit) : DataStore<Preferences> {
    private var told: Long? = null

    override val data: Flow<Preferences> get() = store.data

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        var changeFailed = false
        return try {
            store.updateData { current ->
                try {
                    transform(current)
                } catch (e: Throwable) {
                    changeFailed = true
                    throw e
                }
            }
        } catch (e: IOException) {
            if (changeFailed) throw e
            AppLog.w(TAG, "Settings could not be saved", e)
            if (shouldTell()) onNotSaved()
            store.data.first()
        }
    }

    // a volume drag saves many times a second
    @Synchronized private fun shouldTell(): Boolean {
        val now = System.nanoTime()
        if (told?.let { now - it < TELL_AGAIN_NS } == true) return false
        told = now
        return true
    }

    private companion object {
        const val TELL_AGAIN_NS = 30_000_000_000L
    }
}

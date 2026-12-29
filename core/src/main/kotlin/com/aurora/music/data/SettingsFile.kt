package com.aurora.music.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.InterProcessCoordinator
import androidx.datastore.core.createSingleProcessCoordinator
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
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
import kotlin.coroutines.CoroutineContext

private const val TAG = "SettingsFile"

// a damaged file would end the app at every start, so it is copied aside and the settings start over
fun settingsDataStore(
    file: File,
    scope: CoroutineScope,
    fileSystem: FileSystem = FileSystem.SYSTEM,
    serializer: OkioSerializer<Preferences> = SyncedPreferencesSerializer,
): DataStore<Preferences> = PreferenceDataStoreFactory.create(
    OkioStorage(NewFileIsEmpty(fileSystem), serializer, { path, _ -> UnfinishedSaveIsUnseen(createSingleProcessCoordinator(path.toString())) }) {
        file.absoluteFile.toOkioPath()
    },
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

// datastore counts a save before writing it, so a listener that read the old file in between took it for the new one and missed the save
private class UnfinishedSaveIsUnseen(private val saves: InterProcessCoordinator) : InterProcessCoordinator by saves {
    override suspend fun <T> tryLock(block: suspend (Boolean) -> T): T =
        saves.tryLock { alone -> if (alone) block(true) else withContext(DuringSave) { block(false) } }

    // a save also shows before the file is replaced, so after one that fails the file is read again
    override suspend fun <T> lock(block: suspend () -> T): T = saves.lock {
        try { block() } catch (e: Throwable) { saves.incrementAndGetVersion(); throw e }
    }

    override suspend fun getVersion(): Int = saves.getVersion() - if (currentCoroutineContext()[DuringSave] == null) 0 else 1

    private object DuringSave : CoroutineContext.Element, CoroutineContext.Key<DuringSave> {
        override val key get() = this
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

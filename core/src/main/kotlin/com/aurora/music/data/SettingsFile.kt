package com.aurora.music.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CoroutineScope
import okio.BufferedSink
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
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
    OkioStorage(fileSystem, serializer) { file.absoluteFile.toOkioPath() },
    ReplaceFileCorruptionHandler { damage ->
        AppLog.w(TAG, "${file.name} is damaged, its settings start over", damage)
        runCatching { keepCopy(file, "corrupt", file.readBytes()) }
        emptyPreferences()
    },
    scope = scope,
)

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

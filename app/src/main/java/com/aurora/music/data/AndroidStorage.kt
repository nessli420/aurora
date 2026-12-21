package com.aurora.music.data

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import java.io.InputStream

private var openSettings: DataStore<Preferences>? = null

// one store for the whole process, the same file can't be open twice
@Synchronized
private fun Context.settings(): DataStore<Preferences> = openSettings
    ?: settingsDataStore(preferencesDataStoreFile("aurora_settings"), CoroutineScope(Dispatchers.IO + SupervisorJob())).also { openSettings = it }

fun SettingsStore(context: Context, onNotSaved: () -> Unit = {}) = SettingsStore(context.settings(), context.filesDir, context.cacheDir, onNotSaved)

fun androidFileUri(path: String): String = Uri.fromFile(File(path)).toString()

fun Context.openUri(uri: String): InputStream? = applicationContext.contentResolver.openInputStream(Uri.parse(uri))

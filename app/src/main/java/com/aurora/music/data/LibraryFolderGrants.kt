package com.aurora.music.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Android grants one read permission per tree even if several library features use it. */
class LibraryFolderGrants(private val context: Context, private val settings: SettingsStore) {
    private val cue = CueLibrary(context)
    private val mutex = Mutex()
    private val resolver get() = context.contentResolver

    suspend fun addMusic(tree: Uri) = edit(tree) {
        val uri = tree.toString()
        val path = MusicFolderTree.path(uri)
        // Replace a path saved by older versions when the same folder is picked again.
        val chosen = settings.localFolders.first().filterNot { it.startsWith("/") && it.equals(path, ignoreCase = true) }
        settings.setLocalFolders(chosen.toSet() + uri)
    }

    suspend fun removeMusic(value: String) = edit { settings.setLocalFolders(settings.localFolders.first() - value) }
    suspend fun useWholeDevice() = edit { settings.setLocalFolders(emptySet()) }
    suspend fun addCue(tree: Uri) = edit(tree) { cue.add(tree) }
    suspend fun removeCue(value: String) = edit { cue.remove(value) }
    suspend fun setCover(tree: Uri?) = edit(tree) { settings.setAnimatedCoversFolder(tree?.toString().orEmpty()) }

    private suspend fun references(): Set<String> =
        (settings.localFolders.first() + settings.animatedCoversFolder.first() + cue.folders().map { it.uri })
            .filterTo(mutableSetOf()) { it.startsWith("content://") }

    private suspend fun edit(tree: Uri? = null, save: suspend () -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            withContext(NonCancellable) {
                val before = references()
                val alreadyGranted = tree != null && resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
                if (tree != null) resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    save()
                } finally {
                    val candidates = if (tree != null && !alreadyGranted) before + tree.toString() else before
                    for (unused in candidates - references()) {
                        try { resolver.releasePersistableUriPermission(Uri.parse(unused), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        catch (_: SecurityException) { /* the provider already revoked this grant */ }
                    }
                }
            }
        }
    }
}

package com.aurora.music.data

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import com.google.gson.Gson
import java.io.File
import java.io.FileNotFoundException

// Keys are provider document IDs. MediaStore can gain or lose a matching row between sessions,
// so keep the document even when MediaStore currently supplies the song.
// A document without a song has not been read yet, or MediaStore supplies it.
internal data class MusicDocument(val path: String, val size: Long, val modified: Long, var song: Song? = null, var retryTags: Boolean = false,
    var albumArtist: String? = null)
// partial: some of its directories were never listed
internal data class MusicFolderSnapshot(val excluded: Set<String>, val documents: MutableMap<String, MusicDocument>, val partial: Boolean = false)

internal class MusicFolderIndex(context: Context) {
    private val directory = File(context.noBackupFilesDir, "music-folders-v1")
    private val gson = Gson()

    private fun filename(tree: Uri) = sha256Hex(tree.toString()) + ".json"
    private fun file(tree: Uri) = AtomicFile(File(directory, filename(tree)))

    fun read(tree: Uri): MusicFolderSnapshot? = try {
        file(tree).openRead().bufferedReader().use { gson.fromJson(it, MusicFolderSnapshot::class.java) }
    } catch (_: FileNotFoundException) {
        null
    } catch (e: Exception) {
        AppLog.w("LocalLibrary", "Unable to read saved folder index (${e.javaClass.simpleName})")
        null
    }

    fun write(tree: Uri, snapshot: MusicFolderSnapshot) {
        val target = file(tree)
        try {
            val output = target.startWrite()
            try {
                val writer = output.bufferedWriter()
                gson.toJson(snapshot, writer)
                writer.flush()
                target.finishWrite(output)
            } catch (failure: Throwable) {
                target.failWrite(output)
                throw failure
            }
        } catch (e: Exception) {
            AppLog.w("LocalLibrary", "Unable to save folder index (${e.javaClass.simpleName})")
        }
    }

    fun retain(trees: Collection<Uri>) {
        val selected = trees.mapTo(hashSetOf(), ::filename)
        directory.listFiles()?.filter { it.name.removeSuffix(".new").removeSuffix(".bak") !in selected }
            ?.forEach { it.delete() }
    }
}

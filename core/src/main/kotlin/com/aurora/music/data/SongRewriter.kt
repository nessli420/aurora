package com.aurora.music.data

import com.aurora.music.util.AppLog
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.UUID

data class SongAddress(val uri: String, val path: String)

// android can't swap a finished file in for a song, it has to be emptied and filled again
// whole copies wait in the folder until that has worked, so neither full storage nor a killed app costs the song
class SongRewriter(
    private val folder: File,
    private val read: (SongAddress) -> InputStream?,
    private val overwrite: (SongAddress) -> OutputStream?,
    // 0 when android won't tell
    private val freeSpace: (SongAddress) -> Long = { File(it.path).parentFile?.usableSpace ?: 0 },
) {
    // cutOff songs are still incomplete because they can't be written right now
    data class Leftovers(val finished: List<SongAddress>, val cutOff: List<SongAddress>)

    private enum class Match { WHOLE, CUT, OTHER }

    // false leaves the song as it was; if even that can't be written, the copies stay for finishLeftovers
    @Synchronized
    fun rewrite(song: SongAddress, edit: (File) -> Unit): Boolean {
        if (finishLeftovers().cutOff.any { it.path == song.path }) return false
        val work = File(folder, UUID.randomUUID().toString())
        val original = copyIn(work, ORIGINAL, song)
        val edited = copyIn(work, EDITED, song)
        var ready = false
        try {
            if (!work.mkdirs()) throw IOException("Could not create ${work.path}")
            val source = read(song) ?: return false
            source.use { input -> original.outputStream().use { input.copyTo(it); it.fd.sync() } }
            if (compare(song, original) != Match.WHOLE) throw IOException("The song could not be read completely")
            original.copyTo(edited)
            edit(edited)
            if (freeSpace(song) in 1 until edited.length() - original.length()) throw IOException("No room for the larger song")
            RandomAccessFile(edited, "rw").use { it.fd.sync() }
            writeNote(work, song)
            ready = true
        } finally {
            if (!ready) work.deleteRecursively()
        }
        if (fill(song, edited)) {
            discard(work)
            return true
        }
        // until it is emptied again the song may hold a piece of the edited copy; after that the copy's room may be needed
        if (matches(song, original) || fill(song, original) { edited.delete() }) discard(work)
        return false
    }

    @Synchronized
    fun finishLeftovers(): Leftovers {
        val finished = ArrayList<SongAddress>()
        val cutOff = ArrayList<SongAddress>()
        for (work in folder.listFiles().orEmpty()) {
            val note = File(work, NOTE)
            // without a note the song was never touched
            if (!note.exists()) { work.deleteRecursively(); continue }
            val song = try { DataInputStream(note.inputStream()).use { SongAddress(it.readUTF(), it.readUTF()) } }
                catch (e: IOException) { AppLog.w(TAG, "Could not read a leftover", e); continue }
            when (finish(song, work)) {
                true -> { discard(work); finished += song }
                false -> cutOff += song
                null -> Unit
            }
        }
        return Leftovers(finished, cutOff)
    }

    // null while the song can't be read, for example because its card is away
    private fun finish(song: SongAddress, work: File): Boolean? {
        var cut = false
        for (copy in listOf(EDITED, ORIGINAL).map { copyIn(work, it, song) }.filter(File::exists)) {
            if (!cut) when (runCatching { compare(song, copy) }.getOrElse { return if (deleted(song)) true else null }) {
                Match.WHOLE -> return true
                Match.CUT -> cut = true
                Match.OTHER -> continue
            }
            if (fill(song, copy)) return true
        }
        // a song that is neither copy nor cut was replaced by somebody since, theirs stays
        // one that was never emptied only begins like the edited copy
        return !cut || matches(song, copyIn(work, ORIGINAL, song))
    }

    // the tag library picks its reader by the extension
    private fun copyIn(work: File, name: String, song: SongAddress) = File(work, "$name.${File(song.path).extension}")

    private fun deleted(song: SongAddress): Boolean = File(song.path).let { !it.exists() && it.parentFile?.isDirectory == true }

    private fun fill(song: SongAddress, copy: File, emptied: () -> Unit = {}): Boolean = try {
        overwrite(song)?.use { output ->
            emptied()
            copy.inputStream().use { it.copyTo(output) }
            output.flush()
            // a failing card may tell only here
            (output as? FileOutputStream)?.fd?.sync()
        }
        matches(song, copy)
    } catch (e: Exception) {
        AppLog.w(TAG, "Could not write ${song.path}", e)
        false
    }

    private fun matches(song: SongAddress, copy: File): Boolean = runCatching { compare(song, copy) }.getOrNull() == Match.WHOLE

    // a cut song is the beginning of its copy, after a power cut followed by zeros or old blocks of the card
    private fun compare(song: SongAddress, copy: File): Match {
        val source = read(song) ?: throw IOException("No access to ${song.path}")
        source.use { input ->
            copy.inputStream().use { reference ->
                val ours = ByteArray(CHUNK)
                val whole = ByteArray(CHUNK)
                var length = 0L
                var same = 0L
                var zeros = true
                while (true) {
                    val count = input.fill(ours)
                    if (count == 0) break
                    if (count > reference.fill(whole)) return Match.OTHER
                    for (i in 0 until count) {
                        if (same == length + i && ours[i] == whole[i]) same++
                        else if (ours[i] != 0.toByte()) zeros = false
                    }
                    length += count
                }
                return when {
                    same == length && length == copy.length() -> Match.WHOLE
                    same == length || zeros || same >= CHUNK -> Match.CUT
                    else -> Match.OTHER
                }
            }
        }
    }

    private fun InputStream.fill(buffer: ByteArray): Int {
        var count = 0
        while (count < buffer.size) {
            val n = read(buffer, count, buffer.size - count)
            if (n < 0) break
            count += n
        }
        return count
    }

    private fun writeNote(work: File, song: SongAddress) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run { writeUTF(song.uri); writeUTF(song.path) }
        persistBackupFileAtomically(File(work, NOTE), bytes.toByteArray())
    }

    // the note goes first, so a half deleted folder is never taken for an unfinished save
    private fun discard(work: File) {
        File(work, NOTE).delete()
        work.deleteRecursively()
    }

    private companion object {
        const val TAG = "SongRewriter"
        const val ORIGINAL = "original"
        const val EDITED = "edited"
        const val NOTE = "song"
        const val CHUNK = 64 * 1024
    }
}

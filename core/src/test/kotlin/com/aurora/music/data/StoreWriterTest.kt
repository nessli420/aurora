package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.concurrent.thread

class StoreWriterTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aSaveWaitsForAProgramThatHoldsTheFile() {
        val file = temp.newFile("store.json").apply { writeText("old") }
        val held = RandomAccessFile(file, "r")
        val release = thread { Thread.sleep(150); held.close() }
        persistBackupFileAtomically(file, "new".toByteArray())
        release.join()
        assertEquals("new", file.readText())
        assertEquals(listOf("store.json"), temp.root.list()!!.toList())
    }

    @Test fun likesThatCannotBeReadAreKeptBesideTheNewOnes() {
        fun check(name: String, change: () -> Unit) {
            val broken = """{"SOUNDCLOUD":[{"id":"1","title":"Year"""
            val file = File(temp.root, name).apply { writeText(broken) }
            change()
            assertEquals(name, broken, unreadableCopies(file).single().readText())
            assertTrue(name, file.readText() != broken)
        }
        check("guest_likes.json") { GuestLikes(temp.root).add(ServerType.SOUNDCLOUD, Song("1", "One", "A", "", "", 1)) }
        check("guest_library.json") { GuestLikes(temp.root).createPlaylist(ServerType.APPLE_MUSIC, "New") }
        check("soundcloud_pending_likes.json") { SoundCloudPendingLikes(temp.root).set("42", "track:1", PendingLike()) }
    }

    @Test fun aLikeThatCouldNotBeSavedIsSavedLater() {
        var fail = true
        val persist = { file: File, bytes: ByteArray -> if (fail) throw IOException("held") else persistBackupFileAtomically(file, bytes) }
        val store = LocalStore(temp.root, persist)
        store.setLiked("a", true)
        assertFalse(store.flushNow())
        val choices = TrackChoices(temp.root, persist)
        choices.setMatch("key", MatchChoice("video"))
        assertFalse(choices.flushNow())
        fail = false
        assertTrue(store.flushNow())
        assertTrue(choices.flushNow())
        assertEquals(setOf("a"), LocalStore(temp.root).likedIds())
        assertEquals("video", TrackChoices(temp.root).matchFor("key")?.videoId)
    }
}

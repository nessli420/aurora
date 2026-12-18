package com.aurora.music.data.artwork

import com.aurora.music.data.ArtistSeparators
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class CoverThumbnailsTest {
    @get:Rule val temp = TemporaryFolder()

    private object Images : ArtworkImages {
        override fun size(bytes: ByteArray): Pair<Int, Int> = 1 to 1
        override fun isPlaceholder(bytes: ByteArray) = false
    }

    @Test fun bucketsRoundUpSoACopyIsNeverSmallerThanItsBox() {
        assertEquals(64, CoverThumbnails.bucket(1, 1))
        assertEquals(64, CoverThumbnails.bucket(50, 50))
        assertEquals(64, CoverThumbnails.bucket(64, 64))
        assertEquals(96, CoverThumbnails.bucket(65, 40))
        assertEquals(192, CoverThumbnails.bucket(137, 137))
        assertEquals(384, CoverThumbnails.bucket(200, 364))
        assertEquals(512, CoverThumbnails.bucket(512, 512))
        for (side in 1..CoverThumbnails.MAX_BUCKET) {
            val bucket = CoverThumbnails.bucket(side, side)!!
            assertTrue(bucket >= side)
            // never more than one and a half times the box, so the saved copies stay small
            assertTrue("$side -> $bucket", side <= 64 || bucket <= side * 3 / 2)
        }
    }

    @Test fun bigOrUnknownBoxesGetNoThumbnail() {
        assertNull(CoverThumbnails.bucket(513, 513))
        assertNull(CoverThumbnails.bucket(100, 1200))
        assertNull(CoverThumbnails.bucket(0, 100))
        assertNull(CoverThumbnails.bucket(-1, -1))
    }

    @Test fun keysChangeWithTheDataTheSizeAndThePicture() {
        val key = CoverThumbnails.key("file:///a.jpg", 64, "1:2")
        assertEquals(key, CoverThumbnails.key("file:///a.jpg", 64, "1:2"))
        assertEquals(64, key.length)
        assertNotEquals(key, CoverThumbnails.key("file:///b.jpg", 64, "1:2"))
        assertNotEquals(key, CoverThumbnails.key("file:///a.jpg", 96, "1:2"))
        assertNotEquals(key, CoverThumbnails.key("file:///a.jpg", 64, "1:3"))
        assertNotEquals(CoverThumbnails.memoryKey("file:///a.jpg", 64), CoverThumbnails.memoryKey("file:///a.jpg", 96))
        assertNotEquals("file:///a.jpg", CoverThumbnails.memoryKey("file:///a.jpg", 64))
    }

    @Test fun onlyFilesWebImagesAndLookedUpCoversAreEligible() {
        assertTrue(CoverThumbnails.eligible("file:///C:/covers/a.jpg"))
        assertTrue(CoverThumbnails.eligible("https://example.com/a.jpg"))
        assertTrue(CoverThumbnails.eligible(ArtworkUrls.cover("", "Artist", "Album")))
        assertFalse(CoverThumbnails.eligible("content://media/external/audio/albumart/1"))
        assertFalse(CoverThumbnails.eligible("android.resource://com.aurora.music/1"))
        assertFalse(CoverThumbnails.eligible(""))
    }

    @Test fun fileStampsFollowTheFile() = runBlocking {
        val thumbs = CoverThumbnails(temp.newFolder("thumbs"))
        val cover = File(temp.root, "cover.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)); setLastModified(1_000_000) }
        val uri = cover.toURI().toString()
        val first = thumbs.stamp(uri)
        assertNotNull(first)
        cover.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertNotEquals(first, thumbs.stamp(uri))
        cover.delete()
        assertNull(thumbs.stamp(uri))
        assertEquals("", thumbs.stamp("https://example.com/a.jpg"))
        assertNull(thumbs.stamp("content://media/external/audio/albumart/1"))
    }

    @Test fun lookedUpCoverStampsChangeWhenANewCoverIsEmbedded() = runBlocking {
        var payload = byteArrayOf(1, 2, 3)
        val art = temp.newFolder("art")
        val repo = ArtworkRepository(art, { ByteArrayInputStream(payload) }, Images,
            offline = { true }, enabled = { false }, separators = { ArtistSeparators() })
        val thumbs = CoverThumbnails(temp.newFolder("thumbs"), repo)
        val uri = ArtworkUrls.cover("content://media/external/audio/albumart/7", "Artist", "Album")
        assertTrue(ArtworkUrls.isArtwork(uri))
        val first = thumbs.stamp(uri)
        assertNotNull(first)
        assertEquals(first, thumbs.stamp(uri))
        payload = byteArrayOf(9, 9, 9, 9)
        assertNotEquals(first, thumbs.stamp(uri))
        // checking an embedded cover saves nothing and takes no shared lock
        assertTrue(art.list().orEmpty().isEmpty())
    }

    @Test fun savedCopiesAreFoundAgain() {
        val thumbs = CoverThumbnails(temp.newFolder("thumbs"))
        assertNull(thumbs.cached("a"))
        thumbs.save("a", byteArrayOf(1, 2))
        assertEquals(listOf<Byte>(1, 2), thumbs.cached("a")!!.readBytes().toList())
        thumbs.save("a", byteArrayOf(3))
        assertEquals(listOf<Byte>(3), thumbs.cached("a")!!.readBytes().toList())
        thumbs.save("empty", ByteArray(0))
        assertNull(thumbs.cached("empty"))
        thumbs.clear()
        assertNull(thumbs.cached("a"))
    }

    @Test fun trimDropsTheOldestCopiesBelowTheLimit() {
        val dir = temp.newFolder("thumbs")
        val thumbs = CoverThumbnails(dir, limitBytes = 10_000, limitFiles = 1000)
        repeat(20) { i ->
            thumbs.save("k$i", ByteArray(1000))
            thumbs.file("k$i").setLastModified(1_000_000L + i * 1000)
        }
        thumbs.trim()
        val left = dir.listFiles()!!
        assertTrue(left.sumOf { it.length() } <= 7_500)
        // the newest survive
        assertTrue(thumbs.file("k19").isFile)
        assertFalse(thumbs.file("k0").isFile)
    }

    @Test fun trimAlsoCapsTheNumberOfFiles() {
        val dir = temp.newFolder("thumbs")
        val thumbs = CoverThumbnails(dir, limitBytes = Long.MAX_VALUE, limitFiles = 8)
        repeat(12) { i -> thumbs.save("k$i", byteArrayOf(1)); thumbs.file("k$i").setLastModified(1_000_000L + i * 1000) }
        thumbs.trim()
        assertEquals(6, dir.listFiles()!!.size)
        assertTrue(thumbs.file("k11").isFile)
    }
}

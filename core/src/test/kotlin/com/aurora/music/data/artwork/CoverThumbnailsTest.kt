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
import java.util.concurrent.atomic.AtomicInteger

class CoverThumbnailsTest {
    @get:Rule val temp = TemporaryFolder()

    private object Images : ArtworkImages {
        override fun size(bytes: ByteArray): Pair<Int, Int> = 1 to 1
        override fun isPlaceholder(bytes: ByteArray) = false
    }

    @Test fun rowAndGridSizesGetACopyAndThePlayersDoNot() {
        assertTrue(CoverThumbnails.fits(1, 1))
        assertTrue(CoverThumbnails.fits(50, 50))
        assertTrue(CoverThumbnails.fits(364, 200))
        assertTrue(CoverThumbnails.fits(CoverThumbnails.MAX_SIDE, CoverThumbnails.MAX_SIDE))
        assertFalse(CoverThumbnails.fits(CoverThumbnails.MAX_SIDE + 1, 100))
        assertFalse(CoverThumbnails.fits(100, 1200))
        assertFalse(CoverThumbnails.fits(0, 100))
        assertFalse(CoverThumbnails.fits(-1, -1))
    }

    @Test fun keysChangeWithTheDataTheSizeTheFitAndThePicture() {
        val key = CoverThumbnails.key("file:///a.jpg", 50, 50, "FILL/INEXACT", "1:2")
        assertEquals(key, CoverThumbnails.key("file:///a.jpg", 50, 50, "FILL/INEXACT", "1:2"))
        assertEquals(64, key.length)
        assertNotEquals(key, CoverThumbnails.key("file:///b.jpg", 50, 50, "FILL/INEXACT", "1:2"))
        assertNotEquals(key, CoverThumbnails.key("file:///a.jpg", 51, 50, "FILL/INEXACT", "1:2"))
        assertNotEquals(key, CoverThumbnails.key("file:///a.jpg", 50, 51, "FILL/INEXACT", "1:2"))
        assertNotEquals(key, CoverThumbnails.key("file:///a.jpg", 50, 50, "FIT/INEXACT", "1:2"))
        assertNotEquals(key, CoverThumbnails.key("file:///a.jpg", 50, 50, "FILL/INEXACT", "1:3"))
        // the memory key is per cover, coil compares sizes, and never the key the full-size art uses
        assertEquals(CoverThumbnails.memoryKey("file:///a.jpg"), CoverThumbnails.memoryKey("file:///a.jpg"))
        assertNotEquals("file:///a.jpg", CoverThumbnails.memoryKey("file:///a.jpg"))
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
        assertTrue(thumbs.stamp("https://example.com/a.jpg")!!.startsWith("day:"))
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

    @Test fun copiesSavedLaterAreWrittenOnceInTheBackground() = runBlocking {
        val thumbs = CoverThumbnails(temp.newFolder("thumbs"))
        val encodes = AtomicInteger()
        repeat(3) { thumbs.saveLater("a", 4) { encodes.incrementAndGet(); Thread.sleep(50); byteArrayOf(7) } }
        thumbs.saveLater("broken", 4) { throw IllegalStateException("no pixels") }
        thumbs.saveLater("animated", 4) { null }
        thumbs.flush()
        assertEquals(1, encodes.get())
        assertEquals(listOf<Byte>(7), thumbs.cached("a")!!.readBytes().toList())
        assertNull(thumbs.cached("broken"))
        assertNull(thumbs.cached("animated"))
    }

    @Test fun copiesWaitingPastThePixelBudgetAreSkipped() = runBlocking {
        val thumbs = CoverThumbnails(temp.newFolder("thumbs"))
        val mb = 1024L * 1024
        // one copy is always taken, however big
        thumbs.saveLater("first", 30 * mb) { Thread.sleep(100); byteArrayOf(1) }
        thumbs.saveLater("second", 4 * mb) { byteArrayOf(2) }
        thumbs.saveLater("small", 1 * mb) { byteArrayOf(3) }
        thumbs.flush()
        assertNotNull(thumbs.cached("first"))
        assertNull(thumbs.cached("second"))
        assertNotNull(thumbs.cached("small"))
        // the budget frees up once the queue drains
        thumbs.saveLater("second", 4 * mb) { byteArrayOf(2) }
        thumbs.flush()
        assertNotNull(thumbs.cached("second"))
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

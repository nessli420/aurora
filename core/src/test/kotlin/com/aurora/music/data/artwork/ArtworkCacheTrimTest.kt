package com.aurora.music.data.artwork

import com.aurora.music.data.ArtistSeparators
import com.aurora.music.data.Session
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.remote.ServerMediaAccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class ArtworkCacheTrimTest {
    @get:Rule val temp = TemporaryFolder()

    private object Images : ArtworkImages {
        override fun size(bytes: ByteArray): Pair<Int, Int> = 1 to 1
        override fun isPlaceholder(bytes: ByteArray) = false
    }

    private fun request(id: Int) = ArtworkRequest("Artist", "Album", original = "file:///cover$id")

    @Test fun goingOverBudgetTrimsBelowTheLimitAndKeepsTheNewestCover() = runBlocking {
        val dir = temp.newFolder("covers")
        val payload = ByteArray(8 * 1024 * 1024)
        val repo = ArtworkRepository(dir, { ByteArrayInputStream(payload) }, Images, offline = { true }, enabled = { false }, separators = { ArtistSeparators() })
        val totals = List(9) { id -> repo.open(request(id)) { }; repo.bytes.value }
        assertTrue(totals.all { it <= ArtworkRepository.LIMIT_BYTES })
        assertTrue(totals.zipWithNext().any { (before, after) -> after < before && after <= ArtworkRepository.LIMIT_BYTES / 8 * 7 })
        assertTrue(File(dir, "${request(8).key}.img").isFile)
        assertFalse(File(dir, "${request(0).key}.img").exists())
        assertTrue("what is known about a dropped cover stays", File(dir, "${request(0).key}.fresh").isFile)
    }

    @Test fun notesTakeNoPlaceFromCovers() = runBlocking {
        val dir = temp.newFolder("notes")
        repeat(1300) { i ->
            File(dir, "old$i.img").writeBytes(byteArrayOf(1))
            File(dir, "old$i.fresh").writeText("1")
        }
        val repo = ArtworkRepository(dir, { ByteArrayInputStream(byteArrayOf(2)) }, Images, offline = { true }, enabled = { false }, separators = { ArtistSeparators() })
        // the look at a full folder happens on every thirty-second save
        repeat(32) { repo.open(request(it)) { } }
        assertEquals(1332, dir.list()!!.count { it.endsWith(".img") })
    }

    @Test fun anUnchangedCoverIsNotWrittenAgain() = runBlocking {
        val dir = temp.newFolder("unchanged")
        val payload = byteArrayOf(1, 2, 3)
        val repo = ArtworkRepository(dir, { ByteArrayInputStream(payload) }, Images, offline = { true }, enabled = { false }, separators = { ArtistSeparators() })
        repo.open(request(0)) { }
        // the sidecar holds the save time, a second save would change it
        val fresh = File(dir, "${request(0).key}.fresh")
        val saved = fresh.readText()
        Thread.sleep(20)
        assertArrayEquals(payload, repo.open(request(0)) { it.readBytes() })
        assertTrue(fresh.readText() == saved)
        assertTrue(dir.list()!!.none { it.endsWith(".tmp") })
    }

    // 4.1.0 named them by the whole address
    @Test fun coversSavedWithTheLoginInTheirAddressStay() = runBlocking {
        val session = Session("http://music.local:4533", "mia", "5a1b", "0123456789abcdef0123456789abcdef")
        val address = "http://music.local:4533/rest/getCoverArt.view?id=al-1&size=600&u=mia&t=${session.token}&s=${session.salt}&v=1.16.1&c=Aurora&f=json"
        val former = ArtworkRequest("Artist", "Album", "", address, 0)
        val cover = former.copy(original = ServerLinks.withoutLogin(address))
        assertFalse(former.key == cover.key)
        val asked = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { asked.incrementAndGet(); throw IOException("out of reach") }.build()
        for (offline in listOf(true, false)) {
            val dir = temp.newFolder("login $offline")
            File(dir, "${former.key}.img").writeBytes(byteArrayOf(7))
            File(dir, "${former.key}.fresh").writeText("${System.currentTimeMillis() + 60_000}")
            val repo = ArtworkRepository(dir, { null }, Images, { offline }, { false }, { ArtistSeparators() }, http = http,
                signed = ServerMediaAccess({ listOf(session) }, { emptyList() })::sign)
            repeat(2) { assertArrayEquals(byteArrayOf(7), repo.open(cover) { it.readBytes() }) }
            assertEquals(setOf("${cover.key}.img", "${cover.key}.fresh"), dir.list()!!.toSet())
        }
        assertEquals("they need no second fetch", 0, asked.get())
    }

    // the first start after an update asks for the accounts with every cover on the screen, and reading them takes a thread too
    @Test fun coversThatWaitForTheAccountsHoldNoThread() = runBlocking {
        val session = Session("http://music.local:4533", "mia", "5a1b", "0123456789abcdef0123456789abcdef")
        fun address(id: Int) = "http://music.local:4533/rest/getCoverArt.view?id=al-$id&size=600&u=mia&t=${session.token}&s=${session.salt}&v=1.16.1&c=Aurora&f=json"
        val dir = temp.newFolder("many")
        val covers = List(40) { ArtworkRequest("Artist", "Album $it", "", ServerLinks.withoutLogin(address(it)), 0) }
        covers.forEachIndexed { i, cover -> File(dir, "${cover.copy(original = address(i)).key}.img").writeBytes(byteArrayOf(7)) }
        val asked = AtomicInteger()
        val tenAsked = CompletableDeferred<Unit>()
        val access = ServerMediaAccess({ if (asked.incrementAndGet() == 10) tenAsked.complete(Unit); tenAsked.await(); listOf(session) }, { emptyList() })
        val repo = ArtworkRepository(dir, { null }, Images, { true }, { false }, { ArtistSeparators() }, signed = access::sign)
        val io = CoroutineScope(Dispatchers.IO)
        val done = CountDownLatch(1)
        repeat(maxOf(64, Runtime.getRuntime().availableProcessors()) - 4) { io.launch { done.await() } }
        try {
            val opened = io.async { covers.map { async { repo.open(it) { file -> file.length() } } }.awaitAll() }
            assertEquals(List(40) { 1L }, withTimeout(60_000) { opened.await() })
        } finally {
            tenAsked.complete(Unit)
            done.countDown()
        }
    }

    @Test fun aNewCoverReplacesTheOneAlreadySaved() = runBlocking {
        val dir = temp.newFolder("replace")
        var payload = byteArrayOf(1)
        val repo = ArtworkRepository(dir, { ByteArrayInputStream(payload) }, Images, offline = { true }, enabled = { false }, separators = { ArtistSeparators() })
        repo.open(request(0)) { }
        payload = byteArrayOf(2, 2)
        assertArrayEquals(payload, repo.open(request(0)) { it.readBytes() })
    }
}

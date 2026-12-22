package com.aurora.music.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

// a long list an account keeps online, read page by page and only as far as somebody asks for it.
// what was read stays, so after a failure only the page that is missing is asked for again
internal class PagedListing<T : Any>(private val key: (T) -> Any, private val next: suspend () -> Page<T>) {
    class Page<T>(val items: List<T>, val last: Boolean)

    private val lock = Mutex()
    private val keys = HashSet<Any>()
    @Volatile private var items = emptyList<T>()
    @Volatile private var ended = false
    @Volatile private var lastRead = System.nanoTime()

    val started: Long = System.nanoTime()
    val idleMs: Long get() = (System.nanoTime() - lastRead) / 1_000_000
    // all there is so far, which can be more than was asked for
    val read: List<T> get() = items

    // callers take turns page by page, so whoever needs only the start doesn't wait for the whole list
    suspend fun upTo(count: Int): List<T> {
        while (items.size < count && !ended) lock.withLock {
            if (items.size < count && !ended) {
                val page = twice(next)
                items = items + page.items.filter { keys.add(key(it)) }
                lastRead = System.nanoTime()
                ended = page.last
            }
        }
        return items.take(count)
    }

    // whether part goes to the end of the list; only then is something it lacks not on the list
    fun isWhole(part: List<T>): Boolean = ended && part.size == items.size
}

// a connection that was lost may be back a second later. a refusal has a type of its own and won't be any different by then
internal suspend fun <T> twice(ask: suspend () -> T): T = try { ask() } catch (e: IOException) {
    if (e.javaClass != IOException::class.java) throw e
    delay(1_000)
    ask()
}

// one account's listings, each dropped a minute after its last page came so that a large library doesn't stay in memory
internal class ListingCache(private val keepMs: Long = 60_000) {
    private val listings = ConcurrentHashMap<String, PagedListing<*>>()
    private val cleaner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val size: Int get() = listings.size

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(path: String, usable: (started: Long) -> Boolean = { true }, make: () -> PagedListing<T>): PagedListing<T> =
        listings.compute(path) { _, kept ->
            kept?.takeIf { it.idleMs < keepMs && usable(it.started) } ?: make().also { dropLater(path, it) }
        } as PagedListing<T>

    fun forget(path: String) { listings.remove(path) }

    // after a change; whoever is still reading an old listing finishes it, but it isn't handed out any more
    fun clear() = listings.clear()

    private fun dropLater(path: String, listing: PagedListing<*>) {
        cleaner.launch {
            while (listing.idleMs < keepMs) delay(keepMs - listing.idleMs)
            listings.remove(path, listing)
        }
    }
}

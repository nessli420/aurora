package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class DuplicateFinderTest {
    @get:Rule val temp = TemporaryFolder()

    private fun repository(page: (offset: Int, count: Int) -> List<Song>): MusicRepository {
        val backend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
            when (method.name) {
                "getSession" -> Session("https://music.example", "listener", "", "", ServerType.SOUNDCLOUD)
                "songsPage" -> page(args[0] as Int, args[1] as Int)
                "librarySongs" -> page(0, args[0] as Int)
                "distinct" -> args[0]
                "playbackSourceIdentity" -> PlaybackSourceIdentity(source = com.aurora.music.data.rules.RuleSource.STREAM)
                "getSupportsOfflineBrowsing" -> false
                "ping" -> true
                "toString" -> "PagedLibrary"
                "hashCode" -> 1
                "equals" -> false
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend
        return MusicRepository({ backend }, DownloadManager(temp.newFolder(), { it }, { null }))
    }

    @Test fun theLastSongsOfALargeLibraryAreComparedToo() = runBlocking {
        val songs = (1..6_000).map { Song("$it", if (it > 5_998) "Twice" else "Song $it", "Artist", "Album", "", 180) }
        val found = DuplicateFinder.scan(repository { offset, count -> songs.drop(offset).take(count) })
        assertEquals(6_000, found.scanned)
        assertEquals(listOf(listOf("5999", "6000")), found.groups.map { group -> group.songs.map { it.id } })
    }

    @Test fun aLibraryThatCouldNotBeReadIsNotOneWithoutDuplicates() {
        val repository = repository { _, _ -> error("sign-in expired") }
        val failure = assertThrows(IllegalStateException::class.java) { runBlocking { DuplicateFinder.scan(repository) } }
        assertEquals("sign-in expired", failure.message)
    }
}

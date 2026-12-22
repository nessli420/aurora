package com.aurora.music.data

import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.coroutines.coroutineContext

class MergedLikedSongsTest {
    @get:Rule val folder = TemporaryFolder()
    private class Source(override val session: Session, private val liked: List<Song>, private val extraIds: Set<String>, private val down: Boolean = false,
        private val answers: suspend () -> Unit = {}) : MediaBackend {
        override suspend fun ping() = true
        override suspend fun home() = HomeData(starred = liked)
        var waitsMs: Long? = null
        override suspend fun allAlbums() = emptyList<Album>().also { waitsMs = coroutineContext[ListDeadline]?.leftMs }
        override suspend fun allArtists() = emptyList<Artist>().also { waitsMs = coroutineContext[ListDeadline]?.leftMs }
        override suspend fun allPlaylists() = emptyList<Playlist>()
        override suspend fun allSongs() = liked
        override suspend fun starredSongs(): List<Song> { answers(); return liked }
        override suspend fun starredCount() = liked.size
        override suspend fun starredIds() = if (down) throw java.io.IOException("down") else liked.map { it.id }.toSet() + extraIds
        override suspend fun likedSongIds(ids: List<String>): Set<String> = if (down) throw java.io.IOException("down") else ids.filter { id -> liked.any { it.id == id } }.toSet()
        override suspend fun songFor(id: String) = liked.firstOrNull { it.id == id }
        override suspend fun search(query: String) = SearchResults()
        override suspend fun scrobble(id: String) = Unit
        override suspend fun radio(seedId: String) = emptyList<Song>()
        override suspend fun createPlaylist(name: String) = false
        override suspend fun updatePlaylist(id: String, name: String?, comment: String?) = false
        override suspend fun deletePlaylist(id: String) = false
        override suspend fun setStarred(id: String, starred: Boolean, kind: String) = false
        override suspend fun detail(kind: String, id: String): DetailData? = null
        override suspend fun serverLyrics(song: Song): Lyrics? = null
        override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean) = ""
        override fun coverArtUrl(id: String, size: Int) = ""
    }

    private fun song(id: String, title: String, artist: String, seconds: Int) = Song(id, title, artist, "Album", "", seconds)

    private fun source(name: String, liked: List<Song>, extra: Set<String> = emptySet(), down: Boolean = false, answers: suspend () -> Unit = {}) =
        Source(Session("https://$name.invalid", name, "salt", "token", ServerType.SUBSONIC, "user-$name"), liked, extra, down, answers)

    private suspend fun likesWithin(limitMs: Long, vararg sources: Source): List<String> =
        withTimeout(5_000) { MergedBackend(sources.toList(), sources.first().session).starredSongs(limitMs) }.map { it.id }
    private fun idIn(source: Source, id: String) = "${mergeNamespace(source.session)}$MERGE_NAMESPACE_SEP$id"

    @Test fun aSourceThatNeverAnswersHoldsBackOnlyItsOwnLikes() = runBlocking {
        val silent = source("silent", listOf(song("1", "One", "Tester", 200))) { awaitCancellation() }
        // a request that can't be cancelled must not be waited for either
        val stuck = source("stuck", listOf(song("2", "Two", "Tester", 200))) { withContext(Dispatchers.IO) { Thread.sleep(10_000) } }
        val quick = source("quick", listOf(song("3", "Three", "Tester", 200)))
        assertEquals(listOf(idIn(quick, "3")), likesWithin(100, silent, stuck, quick))
    }

    @Test fun likesAreWaitedForWhenNothingCameInTime() = runBlocking {
        val empty = source("empty", emptyList())
        val late = source("late", listOf(song("1", "One", "Tester", 200))) { delay(300) }
        val silent = source("silent", listOf(song("2", "Two", "Tester", 200))) { awaitCancellation() }
        assertEquals(listOf(idIn(late, "1")), likesWithin(20, empty, late, silent))
        assertEquals(emptyList<String>(), likesWithin(20, empty))
    }

    @Test fun everyLikeCountsWhenAllAnswerInTime() = runBlocking {
        val first = source("first", listOf(song("1", "One", "Tester", 200)))
        val second = source("second", listOf(song("2", "Two", "Tester", 200))) { delay(50) }
        assertEquals(listOf(idIn(first, "1"), idIn(second, "2")), likesWithin(5_000, first, second))
    }

    @Test fun aFailedSourceKeepsTheOthersAnswersAndLeavesOnlyItsSongsUnanswered() = runBlocking {
        val up = source("up", listOf(song("1", "One", "Tester", 200)))
        val down = source("down", emptyList(), down = true)
        val merged = MergedBackend(listOf(up, down), up.session)
        val upIds = listOf("1", "2").map { "${mergeNamespace(up.session)}$MERGE_NAMESPACE_SEP$it" }
        val downId = "${mergeNamespace(down.session)}${MERGE_NAMESPACE_SEP}x"
        val partial = try { merged.likedSongIds(upIds + downId); null } catch (e: PartialLikes) { e }
        assertEquals(setOf(upIds[0]), partial?.liked)
        assertEquals(setOf(downId), partial?.unanswered)
        assertEquals(setOf(upIds[0]), merged.likedSongIds(upIds))
    }

    // it stops waiting after 20 s, and a source has to hand its list over before that
    @Test fun aMergedLibraryTellsItsSourcesHowLongItWaits() = runBlocking {
        val up = source("up", emptyList())
        val merged = MergedBackend(listOf(up), up.session)
        for (read in listOf<suspend () -> Any>({ merged.allAlbums() }, { merged.allArtists() })) {
            up.waitsMs = null
            read()
            assertTrue("${up.waitsMs}", up.waitsMs!! in 15_000..19_000)
        }
    }

    @Test fun aSourceThatCannotListItsLikesIsNamedAndKeepsItsSongs() = runBlocking {
        val up = source("up", listOf(song("1", "One", "Tester", 200)), extra = setOf("album-1"))
        val down = source("down", listOf(song("x", "Two", "Tester", 200)), down = true)
        val merged = MergedBackend(listOf(up, down), up.session)
        fun id(source: MediaBackend, id: String) = "${mergeNamespace(source.session)}$MERGE_NAMESPACE_SEP$id"
        val silent = runCatching { merged.starredIds() }.exceptionOrNull() as SilentSources
        assertEquals(setOf(id(up, "1"), id(up, "album-1")), silent.likedIds)
        assertTrue(silent.covers(id(down, "x")))
        assertTrue(!silent.covers(id(up, "1")) && !silent.covers("x"))
        // not put aside as unreachable: it can still answer everything else
        assertEquals(setOf(id(up, "1"), id(down, "x")), merged.allSongs().map { it.id }.toSet())
    }

    @Test fun likedCountMatchesTheMergedSongListNotEveryStarredId() = runBlocking {
        val first = source("first", listOf(song("1", "Café Lights", "Tester", 200), song("2", "夏の雨", "テスト", 240), song("3", "冬の星", "テスト", 241)),
            extra = setOf("album-9", "artist-4"))
        val second = source("second", listOf(song("a", "Cafe Lights", "Tester", 201), song("b", "Another Song", "Tester", 180)), extra = setOf("album-7"))
        val merged = MergedBackend(listOf(first, second), first.session)
        val songs = merged.starredSongs()
        assertEquals(4, songs.size)
        assertEquals(songs.size, merged.starredCount())
    }

    @Test fun aSoundCloudViewKeepsDistinctLikedUploadsInTheSourcesOrder() = runBlocking {
        val likes = listOf(song("11", "Days", "Band", 199), song("22", "Tonight", "Band", 240), song("33", "Days", "Band", 199))
        val cloud = Source(Session("https://soundcloud.invalid", "listener", "", "fixture", ServerType.SOUNDCLOUD), likes, emptySet())
        val merged = MergedBackend(listOf(source("empty", emptyList()), cloud), cloud.session)
        val tab = merged.libraryView("soundcloud")
        assertEquals(3, tab.starredCount())
        val expected = likes.map { "${mergeNamespace(cloud.session)}$MERGE_NAMESPACE_SEP${it.id}" }
        assertEquals(expected, merged.detail("liked", "soundcloud")!!.tracks.map { it.id })
        assertEquals(expected, merged.collectionTracks("liked", "soundcloud").map { it.id })
        assertEquals(3, merged.starredCount())
    }

    @Test fun allLikesMatchesOnlyOneUploadPerSourceAndKeepsTheBestCopy() = runBlocking {
        val original = song("11", "Days", "Band", 198)
        val laterUpload = original.copy(id = "22", durationSec = 201)
        val cloud = Source(Session("https://soundcloud.invalid", "listener", "", "fixture", ServerType.SOUNDCLOUD),
            listOf(original, laterUpload), emptySet())
        val server = source("server", listOf(original.copy(id = "copy", durationSec = 198, suffix = "flac")))
        val third = source("third", listOf(original.copy(id = "1", durationSec = 198), original.copy(id = "2", durationSec = 202)))
        val merged = MergedBackend(listOf(cloud, server, third), cloud.session)
        val expected = listOf("${mergeNamespace(server.session)}${MERGE_NAMESPACE_SEP}copy", "${mergeNamespace(cloud.session)}${MERGE_NAMESPACE_SEP}22")
        assertEquals(expected, merged.starredSongs().map { it.id })
        assertEquals(expected.size, merged.starredCount())
    }

    @Test fun allLikesKeepsTheFirstPositionOfEachMatchedRecording() = runBlocking {
        val a1 = song("a1", "Days", "Band", 200)
        val x = song("x", "Tonight", "Band", 240)
        val a2 = a1.copy(id = "a2", durationSec = 203)
        val first = source("first", listOf(a1, x, a2))
        val second = source("second", listOf(a1.copy(id = "lossless", suffix = "flac")))
        val merged = MergedBackend(listOf(first, second), first.session)

        assertEquals(listOf("lossless", "x", "a2"), merged.starredSongs().map { stripMergeNamespace(it.id) })
    }

    @Test fun likesWithinATimeLimitKeepBothUploadsOfOneAccount() = runBlocking {
        val cloud = source("cloud", listOf(song("11", "Days", "Band", 199), song("33", "Days", "Band", 199)))
        val other = source("other", listOf(song("22", "Tonight", "Band", 240)))
        assertEquals(listOf(idIn(cloud, "11"), idIn(cloud, "33"), idIn(other, "22")), likesWithin(5_000, cloud, other))
    }

    @Test fun theHomeShelfShowsTheLikesTheLikedSongsList() = runBlocking {
        val cloud = source("cloud", listOf(song("11", "Days", "Band", 199), song("22", "Tonight", "Band", 240), song("33", "Days", "Band", 199)))
        val server = source("server", listOf(song("copy", "Tonight", "Band", 241).copy(suffix = "flac")))
        val merged = MergedBackend(listOf(cloud, server), cloud.session)
        val expected = listOf(idIn(cloud, "11"), idIn(server, "copy"), idIn(cloud, "33"))
        assertEquals(expected, merged.home().starred.map { it.id })
        assertEquals(expected, merged.homeUpdates("library").last().starred.map { it.id })
        assertEquals(expected, merged.starredSongs().map { it.id })
    }

    @Test fun aCopyJoinsTheUploadClosestToItInLength() = runBlocking {
        // the later an account comes, the better its copies are
        suspend fun shown(vararg accounts: List<Pair<String, Int>>): List<String> {
            val sources = accounts.mapIndexed { i, likes -> source("account$i", likes.map { (id, seconds) -> song(id, "Days", "Band", seconds).copy(bitrateKbps = i) }) }
            return MergedBackend(sources, sources.first().session).starredSongs().map { stripMergeNamespace(it.id) }
        }
        assertEquals("the short upload stays beside the copy of the long one", listOf("short", "copy"),
            shown(listOf("short" to 198, "long" to 201), listOf("copy" to 201)))
        assertEquals(listOf("short too", "copy"), shown(listOf("short" to 198), listOf("short too" to 198, "long" to 201), listOf("copy" to 201)))
        assertEquals("with as many on both accounts each has its copy", listOf("copy a", "copy b"),
            shown(listOf("a" to 200, "b" to 201), listOf("copy a" to 201, "copy b" to 202)))
        assertEquals("a copy as long as one of them doesn't wait for the other", listOf("copy", "long"),
            shown(listOf("short" to 198), listOf("middle" to 202, "long" to 205), listOf("copy" to 202)))
    }

    @Test fun anUploadThatTwoAccountsLikeIsListedOnce() = runBlocking {
        // two accounts of one service, and the higher its number the better an upload is
        suspend fun shown(vararg accounts: List<Int>): List<Int> {
            val sources = accounts.mapIndexed { i, likes ->
                Source(Session("https://soundcloud.invalid", "listener$i", "", "fixture", ServerType.SOUNDCLOUD, "$i"),
                    likes.map { song("$it", "Days", "Band", 199).copy(bitrateKbps = it) }, emptySet())
            }
            return MergedBackend(sources, sources.first().session).starredSongs().map { stripMergeNamespace(it.id).toInt() }
        }
        assertEquals(listOf(456, 123), shown(listOf(456), listOf(123, 456)))
        assertEquals(listOf(456, 123), shown(listOf(456), listOf(456, 123)))
        assertEquals("both like both, one after the other", listOf(1, 2), shown(listOf(1, 2), listOf(2, 1)))
        assertEquals("the one in the middle shares a song with each of the others", listOf(1, 2), shown(listOf(1), listOf(1, 2), listOf(2)))
    }

    @Test fun aBetterCopyThatTwoAccountsLikeDoesNotHideTheOthers() = runBlocking {
        val single = song("single", "Days", "Band", 201)
        val compilation = single.copy(id = "compilation", durationSec = 199)
        val album = single.copy(id = "album", durationSec = 200, suffix = "flac")
        val users = listOf(listOf(album, compilation), listOf(album, single)).mapIndexed { i, likes ->
            Source(Session("https://server.invalid", "user$i", "salt", "token", ServerType.SUBSONIC, "$i"), likes, emptySet())
        }
        assertEquals(listOf("album", "compilation"), MergedBackend(users, users.first().session).starredSongs().map { stripMergeNamespace(it.id) })
    }

    @Test fun aDownloadedUploadIsNotPlayedForAnotherOneLikeIt() = runBlocking {
        val days = song("11", "Days", "Band", 200)
        val again = days.copy(id = "22", durationSec = 202)
        suspend fun played(type: ServerType, vararg saved: Song): List<String?> {
            val account = Source(Session("https://service.invalid", "listener", "", "fixture", type, "42"), listOf(days, again), emptySet())
            val files = saved.map { it.copy(id = idIn(account, it.id), streamUrl = "file:///downloads/${it.id}",
                playbackSource = PlaybackSourceIdentity.fromSession(account.session, "", RuleSource.DOWNLOAD)) }
            val merged = MergedBackend(listOf(source("server", emptyList()), account), account.session, priority = { listOf("stream", "local", "downloaded") }, downloads = { files })
            return merged.starredSongs().map { merged.playbackCandidates(it).firstOrNull()?.streamUrl?.substringAfterLast('/') }
        }
        assertEquals(listOf("11", null), played(ServerType.SOUNDCLOUD, days))
        assertEquals(listOf("11", "22"), played(ServerType.SOUNDCLOUD, again, days))
        // one recording can have several ids there
        assertEquals(listOf("11", "11"), played(ServerType.SPOTIFY, days))
        assertEquals(listOf("11", "22"), played(ServerType.SPOTIFY, again, days))
    }

    @Test fun aSongAnAccountListsTwiceShowsItsBetterFileInTheFirstPlace() = runBlocking {
        val days = song("1", "Days", "Band", 199)
        val server = source("server", listOf(days, song("2", "Tonight", "Band", 240), days.copy(suffix = "flac")))
        val merged = MergedBackend(listOf(server, source("other", emptyList())), server.session)
        assertEquals(listOf("1" to "flac", "2" to ""), merged.starredSongs().map { stripMergeNamespace(it.id) to it.suffix })
        assertEquals(2, merged.starredCount())
    }

    @Test fun theViewOfOneStreamingAccountListsTwoAlikeSongsAsTwo() = runBlocking {
        val alike = listOf(song("11", "Days", "Band", 199), song("33", "Days", "Band", 199))
        val cloud = Source(Session("https://soundcloud.invalid", "listener", "", "fixture", ServerType.SOUNDCLOUD), alike, emptySet())
        val server = source("server", alike)
        val merged = MergedBackend(listOf(cloud, server), server.session)
        suspend fun lists(library: MediaBackend) = listOf(library.songsPage(0, 100), library.allSongs(), library.librarySongs(100)).map { it.size }
        assertEquals(listOf(2, 2, 2), lists(merged.libraryView("soundcloud")))
        // a server has a song on its album and once more on a compilation
        assertEquals(listOf(1, 1, 1), lists(merged.libraryView("library")))
        assertEquals(listOf(1, 1, 1), lists(merged))
    }

    @Test fun matchingKeepsOtherScriptsAndFoldsLatinAccents() {
        assertEquals(TrackMatch.key("Beyoncé", "Café"), TrackMatch.key("Beyonce", "Cafe"))
        assertNotEquals(TrackMatch.key("テスト", "夏の雨"), TrackMatch.key("テスト", "冬の星"))
        assertNotEquals(TrackMatch.norm("かき"), TrackMatch.norm("がき"))
        assertEquals(TrackMatch.norm("Song"), TrackMatch.norm("Song (feat. Someone)"))
        assertNotEquals(TrackMatch.identity("!!!"), TrackMatch.identity("…"))
    }

    @Test fun readyOfflineKeepsTheChosenLikedViewAndDownloadsBothSourcesWithALocalPrimary() = runBlocking {
        val local = Session("local://device", "listener", "", "", ServerType.LOCAL)
        val serverTrack = song("42", "From Server", "Server Artist", 210).copy(streamUrl = "aurora-cache://server")
        val serviceTrack = song("42", "From Service", "Service Artist", 120).copy(streamUrl = "aurora-cache://service")
        val server = source("server", listOf(serverTrack))
        val service = Source(Session("https://spotify.invalid", "listener", "", "", ServerType.SPOTIFY), listOf(serviceTrack), emptySet())
        val merged = MergedBackend(listOf(server, service), local)
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { null },
            copyCached = { url, file, _ -> file.writeText(url) })
        var offline = false
        val repository = MusicRepository({ merged }, manager, offlineProvider = { offline })
        suspend fun checklist(id: String) = repository.collectionOffline("liked", id, repository.detail("liked", id)!!, local.accountKey())
        val spotify = checklist("spotify")
        val serviceId = "${mergeNamespace(service.session)}${MERGE_NAMESPACE_SEP}42"
        assertEquals(listOf(serviceId), spotify.observe().first().entries.map { it.song.id })
        assertTrue(spotify.downloadMissing())
        withTimeout(5000) { spotify.observe().first { it.ready == 1 } }
        val all = checklist(ALL_LIKED_ID)
        val status = all.observe().first()
        assertEquals(2, status.total)
        assertEquals(1, status.ready)
        val serverId = "${mergeNamespace(server.session)}${MERGE_NAMESPACE_SEP}42"
        assertEquals(listOf(serverId), status.missing.map { it.song.id })
        assertTrue(all.downloadMissing())
        withTimeout(5000) { all.observe().first { it.ready == 2 } }
        assertEquals(setOf(serviceId, serverId), manager.downloads.value.keys)
        offline = true
        assertEquals(setOf(serviceId, serverId), checklist(ALL_LIKED_ID).observe().first().entries.map { it.song.id }.toSet())
        assertEquals(listOf(serviceId), checklist("spotify").observe().first().entries.map { it.song.id })
        assertEquals(listOf(serverId), checklist(mergeNamespace(server.session)).observe().first().entries.map { it.song.id })
    }
}

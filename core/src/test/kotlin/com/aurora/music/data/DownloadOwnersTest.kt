package com.aurora.music.data

import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger

class DownloadOwnersTest {
    @get:Rule val folder = TemporaryFolder()

    private val home = Session("http://192.168.1.5:4533", "Anna", "", "token")
    private val away = home.copy(server = "https://music.example", username = "anna")
    private val ben = away.copy(username = "ben")
    private var account = home
    private var saved = listOf(home, away, ben)
    private val reads = AtomicInteger()

    private fun provider(session: Session) = PlaybackSourceIdentity.fromSession(session, "").providerId

    private fun manager() = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { uri -> reads.incrementAndGet(); uri.byteInputStream() },
        streamUrlProvider = { id, _, _ -> "file://${account.username}/$id" },
        currentServerIdProvider = { account.server },
        playbackSourceProvider = { PlaybackSourceIdentity.fromSession(account, "") },
        formerAccount = { former, current -> formerAccount(saved, former, current) })

    private fun source() = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
        when (method.name) {
            "getSession" -> account
            "playbackSourceIdentity" -> PlaybackSourceIdentity.fromSession(account, "")
            "playbackCollectionIdentity" -> null
            "streamUrl", "downloadUrl" -> "file://${account.username}/${args!![0]}"
            else -> error("Unexpected ${method.name}")
        }
    } as MediaBackend

    private fun song(id: String, title: String = "Song $id") = Song(id, title, "Artist", "Album", "", 100)

    private suspend fun DownloadManager.awaitSong(id: String) = withTimeout(10_000) { downloads.first { id in it } }.getValue(id)

    @Test fun aLoginAtANewAddressKeepsTheSongsItSavedAtTheOldOne() = runBlocking {
        val downloads = manager()
        assertTrue(downloads.downloadSong(song("a")))
        val before = downloads.awaitSong("a")
        assertEquals(provider(home), before.playbackSource?.providerId)

        account = away
        assertTrue(downloads.downloadSong(song("a")))
        val after = downloads.get("a")!!
        assertEquals(provider(away), after.playbackSource?.providerId)
        assertEquals(away.server, after.serverId)
        assertEquals(before.audioPath, after.audioPath)
        assertEquals(DownloadState.Done, downloads.states.value["a"])
        assertEquals("the song is already there", 1, reads.get())
    }

    @Test fun anotherSongUnderTheSameIdAndAnotherListenerStayApart() = runBlocking {
        val downloads = manager()
        assertTrue(downloads.downloadSong(song("a")))
        val before = downloads.awaitSong("a")
        account = away
        assertFalse(downloads.downloadSong(song("a", "Something else")))
        account = ben
        assertFalse(downloads.downloadSong(song("a")))
        assertEquals(before, downloads.get("a"))
        assertEquals(1, reads.get())
    }

    @Test fun automaticDownloadsOnlyTakeOverFromAnAccountThatIsGone() = runBlocking {
        val downloads = manager()
        assertTrue(downloads.downloadCollection("p", "playlist", "P", "", "", listOf(song("a"))))
        downloads.awaitSong("a")
        account = away
        assertFalse(downloads.reconcilePlaylistDownload(source(), "p", "P", "", "", listOf(song("a"))))
        assertEquals(provider(home), downloads.get("a")!!.playbackSource?.providerId)
        saved = listOf(away, ben)
        assertTrue(downloads.reconcilePlaylistDownload(source(), "p", "P", "", "", listOf(song("a"))))
        assertEquals(provider(away), downloads.get("a")!!.playbackSource?.providerId)
        assertEquals(provider(away), downloads.collections.value.single().sourceProviderId)
        assertEquals(1, reads.get())
    }

    @Test fun anAlbumSavedAtTheOldAddressIsCompletedAtTheNewOne() = runBlocking {
        val downloads = manager()
        assertTrue(downloads.downloadCollection("al", "album", "Album", "", "", listOf(song("a"))))
        downloads.awaitSong("a")
        account = away
        assertTrue(downloads.downloadCollection("al", "album", "Album", "", "", listOf(song("a"), song("b"))))
        downloads.awaitSong("b")
        val album = downloads.collections.value.single()
        assertEquals(listOf("a", "b"), album.trackIds)
        assertEquals(away.server, album.serverId)
        assertEquals(2, reads.get())
        account = ben
        assertFalse(downloads.downloadCollection("al", "album", "Album", "", "", listOf(song("a"))))
        assertEquals(provider(away), downloads.collections.value.single().sourceProviderId)
    }

    @Test fun theOfflineChecklistOffersSongsOfTheOldAddress() = runBlocking {
        val downloads = manager()
        assertTrue(downloads.downloadSong(song("a")))
        downloads.awaitSong("a")
        account = away
        val source = source()
        val page = DetailData(DetailInfo("P", "", "", 0, false, 1, "Playlist"), listOf(song("a").copy(streamUrl = "https://music.example/a")))
        val checklist = MusicRepository({ source }, downloads).collectionOffline("playlist", "p", page, away.accountKey())
        assertEquals(listOf(OfflineTrackState.MISSING), checklist.observe().first().entries.map { it.state })
        assertTrue(checklist.downloadMissing())
        withTimeout(10_000) { checklist.observe().first { it.ready == 1 } }
        assertEquals(1, reads.get())
    }

    @Test fun onlyTheSameUserOfTheSameKindOfServerIsTheSameLogin() {
        fun ask(former: Session, current: Session, among: List<Session> = listOf(former, current)) = formerAccount(among, provider(former), provider(current))
        assertEquals(FormerAccount.SAME_LOGIN, ask(home, away))
        assertEquals(FormerAccount.ANOTHER, ask(home, ben))
        assertEquals(FormerAccount.ANOTHER, ask(home, away.copy(type = ServerType.JELLYFIN)))
        assertEquals(FormerAccount.GONE, ask(home, away, listOf(away)))
        assertEquals("the accounts aren't loaded yet", FormerAccount.ANOTHER, ask(home, away, emptyList()))
        assertEquals(FormerAccount.ANOTHER, formerAccount(listOf(away), null, provider(away)))
        val plex = Session("https://plex.example", "Living room", "", "old token", ServerType.PLEX, "7")
        assertEquals(FormerAccount.SAME_LOGIN, ask(plex, plex.copy(username = "Renamed", token = "new token")))
        assertEquals(FormerAccount.ANOTHER, ask(plex, plex.copy(token = "new token", userId = "8")))
    }
}

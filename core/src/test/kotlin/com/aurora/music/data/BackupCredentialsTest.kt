package com.aurora.music.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.data.remote.ServerLinks
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.zip.ZipInputStream

class BackupCredentialsTest {
    private val directory = Files.createTempDirectory("aurora-backup-credentials-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(directory, "aurora_settings.preferences_pb") }, directory, directory)
    private val manager = BackupManager(store, LocalStore(directory), PlayHistoryStore(directory), directory, directory)
    private val secrets = mapOf(
        "server_type" to ServerType.SUBSONIC.name, "server" to "https://music.example", "username" to "alice",
        "salt" to "SECRET-salt", "token" to "SECRET-token", "sp_client_token" to "SECRET-client",
        "saved_sessions" to Gson().toJson(listOf(
            Session("https://music.example", "alice", "SECRET-saved-salt", "SECRET-saved-token"),
            Session("local", "Me", "", "local", ServerType.LOCAL))),
        "acoustid_key" to "SECRET-acoustid", "lastfm_sk" to "SECRET-lastfm-sk", "lastfm_api_key" to "SECRET-lastfm-key",
        "lastfm_secret" to "SECRET-lastfm-secret", "lastfm_pending_token" to "SECRET-lastfm-pending",
        "listenbrainz_token" to "SECRET-listenbrainz", "discord_token" to "SECRET-discord",
        "musicbrainz_client_id" to "SECRET-mb-id", "musicbrainz_secret" to "SECRET-mb-secret", "musicbrainz_try" to "SECRET-mb-try",
    )
    private val login = MusicBrainzAccount("SECRET-mb-name", "SECRET-mb-access", "SECRET-mb-refresh", 1_800_000_000_000)

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    // the page puts the answer into the listener's language, so it may not be a finished sentence
    @Test fun restoringTellsWhetherTheImpulseResponsesCameBackToo() = runBlocking {
        fun old(prefs: PrefsBackup) = Gson().toJson(AuroraBackup(prefs = prefs)).toByteArray().inputStream()
        assertEquals(RestoredBackup.WHOLE, manager.importArchive(archive(includeSignIns = false).inputStream()).getOrThrow())
        assertEquals(RestoredBackup.WHOLE, manager.importArchive(old(store.exportPrefs())).getOrThrow())
        val named = store.exportPrefs().let { it.copy(strings = it.strings + (BackupArchive.IR_PATH_KEY to "/another/phone/impulse.wav")) }
        assertEquals(RestoredBackup.WITHOUT_IMPULSES, manager.importArchive(old(named)).getOrThrow())
    }

    @Test fun exportedArchiveHasNoCredentials() = runBlocking {
        store.importPrefs(PrefsBackup(strings = secrets, ints = mapOf("ui_theme_mode" to 2)))
        store.saveMusicBrainz(login)
        val json = json(archive(includeSignIns = false))
        assertFalse(json, json.contains("SECRET"))
        val prefs = BackupArchive.decodeJson(json).prefs
        assertEquals(2, prefs.ints["ui_theme_mode"])
        assertEquals("https://music.example", prefs.strings["server"])
        assertTrue(prefs.strings.getValue("saved_sessions").contains("\"LOCAL\""))
    }

    @Test fun restoreWithoutSignInsKeepsThisDevicesAccounts() = runBlocking {
        store.importPrefs(PrefsBackup(strings = secrets, ints = mapOf("ui_theme_mode" to 2)))
        val backup = archive(includeSignIns = false)
        store.importPrefs(PrefsBackup(strings = mapOf("server" to "https://other.example", "token" to "DEVICE-token", "lastfm_sk" to "DEVICE-sk"),
            ints = mapOf("ui_theme_mode" to 5)))
        manager.importArchive(backup.inputStream()).getOrThrow()
        val prefs = store.exportPrefs()
        assertEquals(2, prefs.ints["ui_theme_mode"])
        assertEquals("https://other.example", prefs.strings["server"])
        assertEquals("DEVICE-token", prefs.strings["token"])
        assertEquals("DEVICE-sk", prefs.strings["lastfm_sk"])
        assertEquals("SECRET-discord", prefs.strings["discord_token"])
        assertTrue(prefs.strings.getValue("saved_sessions").contains("SECRET-saved-token"))
    }

    @Test fun restoreWithSignInsAppliesThem() = runBlocking {
        store.importPrefs(PrefsBackup(strings = secrets))
        val backup = archive(includeSignIns = true)
        assertTrue(json(backup).contains("SECRET-lastfm-secret"))
        store.importPrefs(PrefsBackup(strings = mapOf("token" to "DEVICE-token", "discord_token" to "DEVICE-discord")))
        manager.importArchive(backup.inputStream()).getOrThrow()
        val prefs = store.exportPrefs()
        assertEquals("SECRET-token", prefs.strings["token"])
        assertEquals("SECRET-discord", prefs.strings["discord_token"])
    }

    // a refresh token on two devices signs both out
    @Test fun aBackupWithSignInsHasTheMusicBrainzKeyButNeverTheLogin() = runBlocking {
        store.importPrefs(PrefsBackup(strings = secrets))
        store.saveMusicBrainz(login)
        val backup = archive(includeSignIns = true)
        val json = json(backup)
        assertTrue("SECRET-mb-id" in json && "SECRET-mb-secret" in json)
        for (part in listOf("mb-name", "mb-access", "mb-refresh", "1800000000000", "mb-try")) assertFalse(part, part in json || part in manager.export(1L, includeSignIns = true))

        store.clearMusicBrainz()
        store.importPrefs(PrefsBackup(strings = mapOf("musicbrainz_client_id" to "", "musicbrainz_secret" to "")))
        manager.importArchive(backup.inputStream()).getOrThrow()
        assertEquals("SECRET-mb-id" to "SECRET-mb-secret", store.musicBrainzKeys.first())
        assertEquals("not signed in", MusicBrainzAccount(), store.musicBrainz.first())
    }

    @Test fun restoringNeverSignsThisDeviceOutOfMusicBrainz() = runBlocking {
        store.importPrefs(PrefsBackup(strings = secrets))
        val own = MusicBrainzAccount("device", "DEVICE-access", "DEVICE-refresh", 5)
        for (signIns in listOf(true, false)) {
            val backup = archive(signIns)
            store.saveMusicBrainz(own, "DEVICE-id" to "DEVICE-secret")
            manager.importArchive(backup.inputStream()).getOrThrow()
            assertEquals(own, store.musicBrainz.first())
            // its tokens only work with the key they were made with
            assertEquals("DEVICE-id" to "DEVICE-secret", store.musicBrainzKeys.first())
        }
        assertEquals("SECRET-discord", store.discord.first().token)
    }

    @Test fun theMusicBrainzSwitchesOutliveTheLoginAndAreInEveryBackup() = runBlocking {
        suspend fun switches() = store.musicBrainzSend.first() to store.musicBrainzAverage.first()
        assertEquals(true to true, switches())
        store.saveMusicBrainz(login)
        store.setMusicBrainzSend(false)
        store.clearMusicBrainz()
        store.saveMusicBrainz(login, "id" to "secret")
        assertEquals(false to true, switches())
        for (signIns in listOf(true, false)) {
            store.setMusicBrainzSend(false); store.setMusicBrainzAverage(false)
            val backup = archive(signIns)
            store.setMusicBrainzSend(true); store.setMusicBrainzAverage(true)
            manager.importArchive(backup.inputStream()).getOrThrow()
            assertEquals("with sign-ins: $signIns", false to false, switches())
        }
    }

    // covers and songs of a server had the login in their address, and older versions saved them that way
    private val signedCover = "https://music.example/rest/getCoverArt.view?id=1&size=600&u=alice&t=SECRET-link&s=SECRET-link&v=1.16.1&c=Aurora&f=json"
    private val signedSong = "https://jelly.example/Audio/1/universal?UserId=1&MaxStreamingBitrate=192000&ApiKey=SECRET-link"
    private val oldSettings = mapOf(
        "library_pins" to Gson().toJson(listOf(Pin("1", "album", "Album", "Artist", signedCover, "server"), Pin("2", "album", "Other", "Artist", ArtworkUrls.subsonicCover(signedCover, "Artist", "Other"), "server"))),
        "followed_artists" to Gson().toJson(listOf(FollowedArtist("account", "PLEX", false, "3", "Artist", "https://plex.example/library/metadata/3/thumb?X-Plex-Token=SECRET-link", 1))),
        "radio_favorites" to """[{"name":"Station","url":"https://radio.example/live?api_key=OWN-key"}]""")
    private val oldPlaylists = """{"playlists":[{"id":"local-pl-1","title":"Mine","trackIds":["s1\u00011"],"foreign":[""" +
        Gson().toJson(SavedTrack(id = "s1\u00011", title = "Song", artworkUrl = signedCover, streamUrl = signedSong)) + "]}]}"
    private val oldHistory = listOf(PlayEvent("1", "Song", "Artist", "Album", "1", "1", signedCover, 200, 2L),
        PlayEvent("2", "Song", "Artist", "Album", "1", "1", ArtworkUrls.subsonicCover(signedCover, "Artist", "Album"), 200, 1L))

    private fun assertNoLogin(text: String) {
        assertFalse(text, "SECRET" in text)
        for (wrapped in Regex("artwork/v\\d/([A-Za-z0-9_-]+)").findAll(text)) {
            val inside = String(Base64.getUrlDecoder().decode(wrapped.groupValues[1]))
            assertFalse(inside, "SECRET" in inside)
        }
    }

    @Test fun exportedArchiveHasNoLoginInTheAddressesOfCoversAndSongs() = runBlocking {
        val folder = File(directory, "old").apply { mkdirs() }
        File(folder, "local_store.json").writeText(oldPlaylists)
        File(folder, "play_history.json").writeText(Gson().toJson(oldHistory))
        store.importPrefs(PrefsBackup(strings = oldSettings))
        val old = BackupManager(store, LocalStore(folder), PlayHistoryStore(folder), folder, folder)
        val archive = ByteArrayOutputStream().also { old.exportArchive(1L, it).getOrThrow() }.toByteArray()
        entries(archive).values.forEach(::assertNoLogin)
        assertNoLogin(old.export(1L))
        val exported = entries(archive).values.joinToString()
        for (kept in listOf("rest/getCoverArt.view?id", "Audio/1/universal", "library/metadata/3/thumb", "OWN-key")) assertTrue(kept, kept in exported)
    }

    @Test fun anOlderBackupLosesTheLoginsInItsAddressesAndTheDeviceKeepsItsAccounts() = runBlocking {
        store.importPrefs(PrefsBackup(strings = mapOf("server" to "https://music.example", "username" to "alice", "token" to "DEVICE-token")))
        val backup = ByteArrayOutputStream().also {
            BackupArchive.write(AuroraBackup(2, 1L, PrefsBackup(strings = oldSettings), oldPlaylists, oldHistory), it)
        }.toByteArray()
        assertTrue(entries(backup).values.any { "SECRET" in it })
        manager.importArchive(backup.inputStream()).getOrThrow()
        assertEquals("DEVICE-token", store.exportPrefs().strings["token"])
        for (name in listOf("aurora_settings.preferences_pb", "local_store.json", "play_history.json"))
            assertNoLogin(File(directory, name).readText(Charsets.ISO_8859_1))
        assertEquals(listOf("Album", "Other"), store.pins.first().map { it.title })
        val account = Session("https://music.example", "alice", "new-salt", "new-token")
        for (cover in listOf(store.pins.first()[0].coverUrl, PlayHistoryStore(directory).snapshot()[0].artworkUrl, LocalStore(directory).playlists()[0].foreign!![0].artworkUrl!!))
            assertTrue(cover, "&u=alice&t=new-token&s=new-salt&" in ServerLinks.withLogin(cover, listOf(account)))
    }

    // its key may open a server Aurora has no account on, so nothing could put it back
    @Test fun aStationSomebodyTypedKeepsTheLoginInItsAddress() = runBlocking {
        val typed = RadioStation("custom:1", "Mine", "https://other.example/Audio/1/stream?static=true&ApiKey=SECRET-typed", signedCover, custom = true)
        store.importPrefs(PrefsBackup(strings = mapOf("radio_favorites" to Gson().toJson(listOf(typed)))))
        suspend fun station() = store.radioFavorites.first().single { it.uuid == typed.uuid }
        assertEquals(typed.streamUrl, station().streamUrl)
        assertNoLogin(station().faviconUrl!!)
        store.saveRadioStation(RadioStation("2", "Other", "https://radio.example/live"))
        assertEquals(typed.streamUrl, station().streamUrl)

        entries(archive(includeSignIns = false)).values.forEach(::assertNoLogin)
        val backup = archive(includeSignIns = true)
        store.deleteRadioStation(typed.uuid)
        manager.importArchive(backup.inputStream()).getOrThrow()
        assertEquals(typed.streamUrl, station().streamUrl)
        assertNoLogin(station().faviconUrl!!)
    }

    private fun entries(archive: ByteArray): Map<String, String> = ZipInputStream(archive.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes().toString(Charsets.UTF_8) }
    }

    private suspend fun archive(includeSignIns: Boolean) =
        ByteArrayOutputStream().also { manager.exportArchive(1L, it, includeSignIns).getOrThrow() }.toByteArray()

    private fun json(archive: ByteArray) = ZipInputStream(archive.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.first { it.name == "backup.json" }
        zip.readBytes().toString(Charsets.UTF_8)
    }
}

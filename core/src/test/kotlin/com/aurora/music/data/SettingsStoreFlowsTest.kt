package com.aurora.music.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.aurora.music.data.routes.ProcessingRouteRules
import com.aurora.music.data.rules.PresetRuleInput
import com.aurora.music.data.rules.PresetRuleSet
import com.aurora.music.playback.engine.DitherChoice
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class SettingsStoreFlowsTest {
    private val directory = Files.createTempDirectory("aurora-settings-flows-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val edits = AtomicInteger()
    private val real = PreferenceDataStoreFactory.create(scope = scope) { File(directory, "aurora_settings.preferences_pb") }
    private val counted = object : DataStore<Preferences> by real {
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            edits.incrementAndGet()
            return real.updateData(transform)
        }
    }
    private val store = SettingsStore(counted, directory, directory)

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    private fun input() = PresetRuleInput(store.presetRuleContext.current, store.processingRoutes.current, PresetRuleSet(), ProcessingRouteRules())

    @Test fun savedListsRoundTripWithTheirElementTypes() = runBlocking {
        val pin = Pin("1", "album", "Title")
        store.togglePin(pin)
        assertEquals(listOf(pin), store.pins.first())
        val binding = EqBinding("usb", "USB", "HD 600", -3f, listOf(ParamBand(1000f, 2f, 1f)))
        store.upsertEqBinding(binding)
        assertEquals(listOf(binding), store.eqBindings.first())
        val smart = SmartPlaylist("s", "Smart")
        store.saveSmartPlaylist(smart)
        assertEquals(listOf(smart), store.smartPlaylists.first())
        val station = RadioStation("u", "Station")
        store.saveRadioStation(station)
        assertEquals(listOf(station), store.radioFavorites.first())
        val podcast = Podcast("https://feed.example", "Show")
        store.savePodcast(podcast)
        assertEquals(listOf(podcast), store.podcastSubs.first())
        store.addRecentSearch("query")
        assertEquals(listOf("query"), store.recentSearches.first())
    }

    @Test fun hiResAndDitherAreOnUntilSomebodySwitchesThemOff() = runBlocking {
        val fresh = store.playbackPrefs.first()
        assertEquals(listOf(true, DitherChoice.AUTOMATIC, false), listOf(fresh.preferHighRes, fresh.outputRatePolicy.dither, fresh.androidBitPerfect))
        store.setPreferHighRes(false)
        store.updateOutputRatePolicy { it.copy(dither = DitherChoice.OFF) }.getOrThrow()
        store.setAndroidBitPerfect(true)
        val chosen = store.playbackPrefs.first()
        assertEquals(listOf(false, DitherChoice.OFF, true), listOf(chosen.preferHighRes, chosen.outputRatePolicy.dither, chosen.androidBitPerfect))
    }

    @Test fun pageLayoutDefaultsToClassicAndClampsUnknownValues() = runBlocking {
        assertEquals(PageLayout.CLASSIC, store.uiPrefs.first().pageLayout)
        store.setPageLayout(PageLayout.SPOTLIGHT)
        assertEquals(PageLayout.SPOTLIGHT, store.uiPrefs.first().pageLayout)
        store.setPageLayout(99)
        assertEquals(PageLayout.COVER, store.uiPrefs.first().pageLayout)
    }

    @Test fun playlistAutoDownloadsPersistPerAccountAndCanBeDisabledIndependently() = runBlocking {
        assertEquals(emptySet<AutoDownloadPlaylist>(), store.autoDownloadPlaylists.first())
        store.setPlaylistAutoDownload("alice", "playlist", true)
        store.setPlaylistAutoDownload("bob", "playlist", true)
        store.setPlaylistAutoDownload("alice", "playlist", true)
        val reopened = SettingsStore(counted, directory, directory)
        assertEquals(setOf(AutoDownloadPlaylist("alice", "playlist"), AutoDownloadPlaylist("bob", "playlist")),
            reopened.autoDownloadPlaylists.first())
        reopened.setPlaylistAutoDownload("alice", "playlist", false)
        assertEquals(setOf(AutoDownloadPlaylist("bob", "playlist")), store.autoDownloadPlaylists.first())
    }

    private suspend fun styles() = store.uiPrefs.first().run { listOf(pageLayout, barStyle, searchStyle, playerStyle, detailStyle, songListStyle, settingsStyle, otherStyle) }
    private suspend fun saved(vararg picks: Pair<String, Int>, bars: Boolean? = null, search: Boolean? = null) = store.importPrefs(PrefsBackup(ints = picks.toMap(),
        booleans = listOfNotNull(bars?.let { "ui_bars_match_layout" to it }, search?.let { "ui_search_own_layout" to it }).toMap()))

    @Test fun oneLayoutCoversTheWholeAppFromTheStart() = runBlocking {
        assertEquals(true, store.uiPrefs.first().matchLayout)
        store.setPageLayout(PageLayout.CONSOLE)
        assertEquals(true, store.uiPrefs.first().matchLayout)
        assertEquals(List(8) { PageLayout.CONSOLE }, styles())
    }

    @Test fun partsStayAsTheyLookWhenTheMatchingEndsAndComeBackAfterIt() = runBlocking {
        store.setPageLayout(PageLayout.DRIFT)
        store.setMatchLayout(false)
        assertEquals(List(8) { PageLayout.DRIFT }, styles())
        store.setPlayerStyle(PlayerStyle.COVER)
        store.setPageLayout(PageLayout.CLASSIC)
        val mix = listOf(0, 3, 3, 4, 3, 3, 3, 3)
        assertEquals(mix, styles())
        store.setMatchLayout(true)
        assertEquals(List(8) { PageLayout.CLASSIC }, styles())
        store.setMatchLayout(false)
        assertEquals(mix, styles())
    }

    @Test fun aStyleForOnePartEndsTheMatching() = runBlocking {
        store.setPageLayout(PageLayout.SPOTLIGHT)
        store.setSettingsStyle(PageLayout.DRIFT)
        assertEquals(false, store.uiPrefs.first().matchLayout)
        assertEquals(listOf(1, 1, 1, 1, 1, 1, 3, 1), styles())
    }

    @Test fun aMixOfLayoutsFromAnOlderVersionIsKept() = runBlocking {
        saved("ui_page_layout" to 2, "ui_bar_style" to 3, "ui_search_style" to 1, "ui_player_style" to 4, bars = true)
        assertEquals(false, store.uiPrefs.first().matchLayout)
        val mix = listOf(2, 2, 2, 4, 0, 0, 0, 0)
        assertEquals(mix, styles())
        store.setPageLayout(PageLayout.DRIFT)
        assertEquals(listOf(3) + mix.drop(1), styles())
    }

    @Test fun searchWithALayoutOfItsOwnIsKept() = runBlocking {
        saved("ui_search_style" to 1, search = true)
        assertEquals(listOf(0, 0, 1, 0, 0, 0, 0, 0), styles())
    }

    @Test fun anOlderVersionWithOneLayoutEverywhereMatches() = runBlocking {
        saved("ui_page_layout" to 4, "ui_bar_style" to 1, "ui_search_style" to 1, "ui_player_style" to 4, "ui_detail_style" to 4, "ui_song_list_style" to 4,
            "ui_settings_style" to 4, "ui_other_style" to 4, bars = true)
        assertEquals(true, store.uiPrefs.first().matchLayout)
        store.setMatchLayout(false)
        assertEquals(List(8) { PageLayout.COVER }, styles())
    }

    @Test fun olderSettingsBroughtInLaterKeepTheirMix() = runBlocking {
        store.setPageLayout(PageLayout.COVER)
        saved("ui_page_layout" to 2, "ui_player_style" to 1)
        assertEquals(listOf(2, 0, 2, 1, 0, 0, 0, 0), styles())
    }

    @Test fun unknownLayoutsBecomeTheNearestKnownOne() = runBlocking {
        store.setOtherStyle(99)
        assertEquals(PageLayout.COVER, store.uiPrefs.first().otherStyle)
        store.setOtherStyle(-1)
        assertEquals(PageLayout.CLASSIC, store.uiPrefs.first().otherStyle)
    }

    @Test fun playerStyleDefaultsToClassicAndClampsUnknownValues() = runBlocking {
        assertEquals(PlayerStyle.CLASSIC, store.uiPrefs.first().playerStyle)
        store.setPlayerStyle(PlayerStyle.CONSOLE)
        assertEquals(PlayerStyle.CONSOLE, store.uiPrefs.first().playerStyle)
        store.setPlayerStyle(99)
        assertEquals(PlayerStyle.COVER, store.uiPrefs.first().playerStyle)
    }

    @Test fun savedSessionsKeepTheValidityFilter() = runBlocking {
        val valid = Session("https://music.example", "alice", "salt", "token")
        store.importPrefs(PrefsBackup(strings = mapOf("saved_sessions" to Gson().toJson(listOf(valid, valid.copy(token = ""))))))
        assertEquals(listOf(valid), store.savedSessions.first())
    }

    @Test fun aBlankSoundCloudClientIdKeepsTheSavedOne() = runBlocking {
        store.setSoundcloudClientId("abc")
        store.setSoundcloudClientId(" ")
        assertEquals("abc", store.soundcloudClientId.first())
    }

    @Test fun noRulesAndNoSessionSkipTheEdit() = runBlocking {
        assertNull(store.transitionPresetRule(input()).getOrThrow())
        assertEquals(0, edits.get())
    }

    @Test fun aSavedSessionStillReachesTheEdit() = runBlocking {
        store.importPrefs(PrefsBackup(strings = mapOf("processing_rule_session_v1" to "{broken")))
        val before = edits.get()
        store.transitionPresetRule(input())
        assertEquals(before + 1, edits.get())
    }
}

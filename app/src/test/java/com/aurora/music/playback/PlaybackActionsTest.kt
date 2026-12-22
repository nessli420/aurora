package com.aurora.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlaybackActionsTest {
    private val own = listOf(PlaybackService.ACTION_ALARM, PlaybackService.ACTION_ALARM_DISMISS, PlaybackService.ACTION_RECEIVER_START,
        PlaybackService.ACTION_RECEIVER_STOP, PlaybackService.ACTION_PLAY_PAUSE, PlaybackService.ACTION_NEXT, PlaybackService.ACTION_PREV, PlaybackService.ACTION_MIX)

    @Test fun aurorasOwnActionsNeedItsKey() {
        for (action in own) {
            assertTrue(action, PlaybackActions.allowed(action, "key", "key"))
            for (sent in listOf(null, "", "other")) assertFalse(action, PlaybackActions.allowed(action, sent, "key"))
        }
    }

    @Test fun headsetsAndMedia3StartTheServiceWithoutOne() {
        for (action in listOf("android.intent.action.MEDIA_BUTTON", "androidx.media3.session.MediaLibraryService", "android.media.browse.MediaBrowserService"))
            assertTrue(action, PlaybackActions.allowed(action, null, "key"))
    }

    // an intent built without the key does nothing, silently
    @Test fun nobodyBuildsAnActionIntentByHand() {
        val sources = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app/src/main/java") }.first { it.isDirectory }
        val byHand = sources.walk().filter { it.extension == "kt" && it.name != "PlaybackActions.kt" }
            .flatMap { file -> file.readLines().filter { "PlaybackService::class.java" in it && ".setAction(" in it }.map { "${file.name}: ${it.trim()}" } }.toList()
        assertEquals(emptyList<String>(), byHand)
    }
}

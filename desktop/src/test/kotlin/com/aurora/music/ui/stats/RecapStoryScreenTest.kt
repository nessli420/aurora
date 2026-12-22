package com.aurora.music.ui.stats

import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.Insights
import com.aurora.music.data.PlaceZones
import com.aurora.music.data.PlayContext
import com.aurora.music.data.PlayEnding
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.PlayedTrack
import com.aurora.music.data.RecapPeriod
import com.aurora.music.data.RecapStories
import com.aurora.music.data.RecapWindow
import com.aurora.music.data.StorySlide
import com.aurora.music.ui.auth.AccountScene
import com.aurora.music.ui.auth.accountShots
import com.aurora.music.ui.testing.saveTo
import com.aurora.music.ui.screens.stats.RecapStoryDialog
import com.aurora.music.ui.testing.differsFrom
import com.aurora.music.ui.testing.region
import org.jetbrains.skia.Image
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class RecapStoryScreenTest {
    private val zone = ZoneId.systemDefault()
    private val year = RecapWindow.containing(RecapPeriod.YEAR, LocalDate.of(2025, 1, 1))
    private val songs = listOf("Midnight Bloom" to "Lunar Tide", "Velvet Skyline" to "Mara Quinn", "Paper Planes" to "The Foxgloves",
        "Gravity" to "Aerial", "Saltwater" to "Coastlines", "Low Orbit" to "Aerial", "Ferris" to "Mara Quinn")

    private val history: List<PlayEvent> = buildList {
        add(PlayEvent("old", "Midnight Bloom", "Lunar Tide", "Lunar Tide LP", "al", "ar", "", 200, LocalDate.of(2024, 12, 30).atTime(20, 0).atZone(zone).toInstant().toEpochMilli(), 200_000))
        (0 until 240).forEach { i ->
            val (title, artist) = songs[(i * 5 + i / 7) % songs.size]
            val at = LocalDate.of(2025, 1 + i % 12, 1 + i / 12).atTime(listOf(8, 13, 19, 21, 22)[i % 5], i % 60).atZone(zone).toInstant().toEpochMilli()
            add(PlayEvent("s-$title", title, artist, "$artist LP", "al-$artist", "ar-$artist", "", 200, at, if (i % 9 == 0) 20_000 else 200_000))
        }
        add(PlayEvent("imported:|nameless", "Nameless", "", "", "", "", "", 0, LocalDate.of(2025, 3, 3).atTime(9, 0).atZone(zone).toInstant().toEpochMilli(), 120_000, "apple@1"))
    }.sortedByDescending { it.timestamp }

    private val detailed: List<DetailedPlay> = history.filter { it.origin == null && it.timestamp >= year.start.atStartOfDay(zone).toInstant().toEpochMilli() }.mapIndexed { i, e ->
        DetailedPlay("d$i", e.timestamp, e.timestamp + e.listenedMs!!, e.listenedMs!!, PlayedTrack(e.songId, e.title, e.artist, e.album, e.albumId, e.artistId, e.durationSec),
            PlayContext(genre = listOf("Dream Pop", "Shoegaze", "Ambient")[i % 3], shuffle = i % 3 == 0, zone = listOf(PlaceZones.HOME, PlaceZones.WORK, PlaceZones.AWAY, null)[i % 4]),
            if (e.listenedMs!! >= 180_000) PlayEnding.COMPLETED else PlayEnding.SKIPPED, platform = "windows")
    }

    @Test fun yearlyStoryStepsThroughEverySlideAndCloses() {
        var closed = 0
        val expected = RecapStories.build(history, year, Insights.build(detailed, emptyMap(), year.start.atStartOfDay(zone).toInstant().toEpochMilli(), zone), places = true, zone = zone)
        assertTrue(expected.any { it is StorySlide.Places } && expected.any { it is StorySlide.Genres } && expected.any { it is StorySlide.Habits })
        AccountScene("story-year", width = 540, height = 960, seed = {
            playHistory.restore(history)
            settingsStore.setInsightsEnabled(true)
            settingsStore.setInsightsPlaces(true)
            detailed.forEach(listeningDetails::save)
            listeningDetails.summary()
        }) { RecapStoryDialog(year, onDismiss = { closed++ }) }.use { scene ->
            fun shot(i: Int) = scene.settle(2_500).saveTo(accountShots, "story-year-$i-${expected[i]::class.simpleName}")
            var last = shot(0)
            (1 until expected.size).forEach { i ->
                scene.click(400f, 880f)
                val now = shot(i)
                assertTrue("${expected[i]::class.simpleName} looks like the slide before", now.differsFrom(last))
                last = now
            }
            scene.click(400f, 880f)
            scene.click(508f, 35f)
            assertEquals(1, closed)
        }
    }

    @Test fun aSlideThatWasHeldToReadItStays() {
        AccountScene("story-held", width = 540, height = 960, seed = { playHistory.restore(history) }) {
            RecapStoryDialog(year, onDismiss = {})
        }.use { scene ->
            // below the bar that fills as time goes by
            fun slide(image: Image) = image.region(0, 100, 540, 960)
            scene.settle(2_000)
            scene.click(400f, 880f)
            val second = slide(scene.play(2_400))
            // both sides of the slide, one going on and one going back
            for ((x, heldMs) in listOf(400f to 300L, 60f to 800L)) {
                scene.hold(x, 880f, heldMs)
                assertArrayEquals("held for $heldMs ms at $x", second, slide(scene.play(0)))
            }
            scene.click(60f, 880f)
            assertFalse(second.contentEquals(slide(scene.play(1_000))))
        }
    }

    @Test fun monthWithoutListeningClosesAtOnce() {
        var closed = 0
        AccountScene("story-empty", seed = { playHistory.restore(history) }) {
            RecapStoryDialog(RecapWindow.containing(RecapPeriod.MONTH, LocalDate.of(2024, 6, 1)), onDismiss = { closed++ })
        }.use { scene ->
            scene.settle()
            assertEquals(1, closed)
        }
    }
}

package com.aurora.music.viewmodel

import com.aurora.music.data.RadioStation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioControllerTest {
    private val asked = ArrayList<String>()
    private var top: suspend () -> List<RadioStation>? = { delay(100); stations("Popular") }
    private var find: suspend (String) -> List<RadioStation>? = { delay(100); stations("$it station") }

    private fun stations(vararg names: String) = names.map { RadioStation(uuid = it, name = it) }
    private fun TestScope.radio() = RadioController(this, { asked += "top"; top() }, { asked += it; find(it) }, { asked += "#$it"; find(it) })
    private val RadioController.shown get() = state.value.run { if (browsing) popular else results }.map { it.name }

    @Test fun deletingTheTextBringsThePopularStationsBack() = runTest {
        val radio = radio()
        advanceUntilIdle()
        for (typed in listOf("j", "ja", "j", "")) { radio.search(typed); advanceTimeBy(100) }
        assertEquals(RadioUiState(popular = stations("Popular")), radio.state.value)
        advanceUntilIdle()
        assertEquals(RadioUiState(popular = stations("Popular")), radio.state.value)
        assertEquals("no search was worth asking for, and the popular stations were there", listOf("top"), asked)
    }

    @Test fun closingTheSearchKeepsWaitingForPopularStationsOnTheirWay() = runTest {
        top = { delay(5_000); stations("Popular") }
        val radio = radio()
        radio.search("jazz"); advanceTimeBy(1_000)
        assertEquals(listOf("jazz station"), radio.shown)
        radio.clearSearch()
        assertTrue("not an empty list", radio.state.value.loading)
        advanceUntilIdle()
        assertFalse(radio.state.value.loading)
        assertEquals(listOf("Popular"), radio.shown)
        assertEquals(listOf("top", "jazz"), asked)
    }

    @Test fun popularStationsThatComeLateLeaveTheSearchAlone() = runTest {
        for (late in listOf(stations("Popular"), null)) {
            top = { delay(5_000); late }
            val radio = radio()
            radio.byTag("Jazz"); advanceTimeBy(1_000)
            val found = radio.state.value
            assertEquals(listOf("jazz station"), radio.shown)
            advanceTimeBy(3_900)
            radio.byTag("Rock"); advanceTimeBy(150)
            assertEquals(found.copy(popular = late.orEmpty(), activeTag = "Rock", results = stations("rock station")), radio.state.value)
        }
    }

    @Test fun popularStationsDoNotEndTheSpinnerOfASearch() = runTest {
        find = { delay(5_000); stations(it) }
        val radio = radio()
        radio.search("jazz"); advanceTimeBy(1_000)
        assertEquals(stations("Popular"), radio.state.value.popular)
        assertTrue(radio.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf("jazz"), radio.shown)
    }

    @Test fun theLastGenreOrSearchWins() = runTest {
        // an answer that ignores being cancelled and comes last
        find = { withContext(NonCancellable) { delay(if (it == "rock") 5_000 else 10) }; stations(it) }
        val radio = radio()
        radio.byTag("Rock"); advanceTimeBy(100)
        radio.byTag("Jazz"); advanceUntilIdle()
        assertEquals("Jazz", radio.state.value.activeTag)
        assertEquals(listOf("jazz"), radio.shown)
        radio.search("news"); advanceTimeBy(100)
        radio.byTag("Blues"); advanceUntilIdle()
        assertEquals(listOf("blues"), radio.shown)
        assertEquals(listOf("top", "#rock", "#jazz", "#blues"), asked)
    }

    @Test fun whateverFailedCanBeAskedForAgain() = runTest {
        top = { null }
        find = { null }
        val radio = radio()
        advanceUntilIdle()
        assertEquals(RadioUiState(failed = true), radio.state.value)
        radio.search("jazz"); advanceUntilIdle()
        assertEquals(RadioUiState(query = "jazz", failed = true), radio.state.value)
        find = { stations(it) }
        radio.retry(); advanceUntilIdle()
        assertEquals(listOf("jazz"), radio.shown)
        find = { null }
        radio.byTag("Rock"); advanceUntilIdle()
        assertTrue(radio.state.value.failed)
        find = { stations(it) }
        radio.retry(); advanceUntilIdle()
        assertEquals(listOf("rock"), radio.shown)
        assertFalse(radio.state.value.failed)

        // back from the genre, the popular stations are asked for again without a button
        top = { stations("Popular") }
        radio.clearSearch(); advanceUntilIdle()
        assertEquals(RadioUiState(popular = stations("Popular")), radio.state.value)

        top = { null }
        val offline = radio()
        advanceUntilIdle()
        top = { stations("Popular") }
        offline.retry()
        assertTrue(offline.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf("Popular"), offline.shown)
    }
}

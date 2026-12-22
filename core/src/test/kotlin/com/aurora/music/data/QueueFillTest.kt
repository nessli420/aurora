package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueFillTest {
    // lower case songs are of the list, upper case ones were added by hand
    private fun following(queue: String, current: Int) = QueueFill.following(queue.length, current) { queue[it].isLowerCase() }
    private fun preceding(queue: String, current: Int) = QueueFill.preceding(queue.length, current) { queue[it].isLowerCase() }
    private fun ahead(queue: String, current: Int) = QueueFill.ahead(queue.length, current) { queue[it].isLowerCase() }?.let { queue.substring(it.first, it.last + 1) }

    @Test fun theRestOfAListFollowsItsLastSongWhateverWasAdded() {
        assertEquals(3, following("abc", 0))
        assertEquals("added to the queue", 3, following("abcX", 0))
        assertEquals("picked to play next", 4, following("aXbc", 0))
        assertEquals(4, following("aXbcYZ", 1))
        assertNull("another queue", following("XYZ", 0))
        assertNull(following("", -1))
    }

    @Test fun songsPickedToPlayNextStayNextWhenTheListHasPlayedUpToThere() {
        assertEquals(4, following("abcX", 2))
        assertEquals("never before the playing song", 5, following("abcXY", 3))
        assertEquals(5, following("abcXY", 4))
    }

    @Test fun theSongsBeforeTheFirstOneNeverLandAheadOfThePlayingOne() {
        assertEquals(0, preceding("abc", 0))
        assertEquals(1, preceding("Xabc", 2))
        assertEquals(0, preceding("Xabc", 0))
        assertNull(preceding("XY", 0))
    }

    @Test fun whatPlaysNextIsLeftAloneWhenTheRestIsMixedIn() {
        assertEquals("cde", ahead("abcde", 0))
        assertEquals("e", ahead("abcde", 2))
        assertEquals("", ahead("abcde", 3))
        assertEquals("", ahead("abcde", 4))
        assertEquals("songs added at the end stay there", "cde", ahead("abcdeX", 0))
        assertEquals("songs picked to play next stay next", "bcd", ahead("aXYbcd", 0))
        assertEquals("a song moved in between is mixed with the others", "cXd", ahead("abcXd", 0))
        assertEquals("", ahead("abX", 1))
        assertNull(ahead("X", 0))
    }

    // where a song stands in the alphabet is its place in the list
    private fun inOrder(queue: String, current: Int) =
        QueueFill.inOrder(queue.length, current) { i -> (queue[i] - 'a').takeIf { queue[i].isLowerCase() } }.joinToString("") { "${queue[it]}" }

    @Test fun aShuffledQueueGoesBackToItsListAndKeepsWhatWasPutIn() {
        assertEquals("abcd", inOrder("cadb", 0))
        assertEquals("picked to play next", "abXYcd", inOrder("cbXYda", 1))
        assertEquals("the picked song plays, and the list goes on behind it", "aXYbcd", inOrder("caXYdb", 2))
        assertEquals("added to the end", "abcdXY", inOrder("cbdaXY", 1))
        assertEquals("both", "abXcdY", inOrder("cbXdaY", 1))
        assertEquals("one that isn't next goes to the end", "abcdX", inOrder("cbdXa", 1))
        assertEquals("before the first song of the list", "Xabc", inOrder("Xbac", 1))
        assertEquals("nothing of the list is left", "XY", inOrder("XY", 0))
        assertEquals("", inOrder("", -1))
    }

    @Test fun mixingSpreadsTheNewSongsAndLosesNone() {
        val ahead = List(100) { it }
        val mixed = QueueFill.mix(ahead, List(900) { 100 + it }, Random(5))
        assertEquals(List(1_000) { it }, mixed.sorted())
        assertEquals("songs already there keep their order", ahead, mixed.filter { it < 100 })
        assertTrue("the first songs are not only those of the first page", mixed.take(100).count { it >= 100 } in 75..98)
        assertTrue("nor do the new ones come in their own order", mixed.filter { it >= 100 }.zipWithNext().any { (a, b) -> a > b })
        assertEquals(listOf(1, 2), QueueFill.mix(listOf(1, 2), emptyList()))
        assertEquals(listOf(1), QueueFill.mix(emptyList(), listOf(1)))
    }
}

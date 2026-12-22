package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DroppedSongsTest {
    private fun queue(ids: String) = ids.map { Song("$it", "Title $it", "Artist", "Album", "", 180) }
    private fun ids(queue: String) = queue.map { "$it" }

    private fun DroppedSongs.undone(now: String): String {
        val songs = now.mapTo(ArrayList()) { "$it" }
        missingFrom(songs).forEach { (index, back) -> songs.addAll(index, back.map { it.id }) }
        return songs.joinToString("")
    }

    @Test fun everyCopyGoesBackToItsPlace() {
        val dropped = DroppedSongs(queue("abacaad")) { it.id == "a" }
        assertEquals(listOf(0, 2, 4, 5), dropped.indices)
        assertEquals("abacaad", dropped.undone("bcd"))
        assertEquals("neighbours come back in one step", listOf(0, 2, 4), dropped.missingFrom(ids("bcd")).map { it.first })
    }

    @Test fun songsThatJoinedBehindStayThere() =
        assertEquals("abcxy", DroppedSongs(queue("abc")) { it.id == "b" }.undone("acxy"))

    @Test fun theyGoBackBehindTheSongTheyFollowedWhateverJoinedInBetween() {
        val dropped = DroppedSongs(queue("abcde")) { it.id in "ade" }
        assertEquals("abxycdez", dropped.undone("bxycz"))
        assertEquals("a b that joined in front is the first b", "abxbcde", dropped.undone("bxbc"))
        assertEquals("another order is another queue", "cb", dropped.undone("cb"))
    }

    @Test fun anotherQueueIsLeftAlone() {
        assertEquals("xyz", DroppedSongs(queue("abc")) { it.id == "b" }.undone("xyz"))
        assertEquals("a", DroppedSongs(queue("abc")) { it.id == "b" }.undone("a"))
        assertEquals("xyz", DroppedSongs(queue("abc")) { true }.undone("xyz"))
    }

    @Test fun aQueueThatWasEmptiedComesBackWhole() =
        assertEquals("abc", DroppedSongs(queue("abc")) { true }.undone(""))

    @Test fun theOrderWithoutShuffleTakesThemBackWhereTheyBelong() {
        // more of the library came in between
        assertEquals(ids("abcdef"), DroppedSongs(queue("cad")) { it.id in "ac" }.placed(ids("bdef"), ids("abcdef")))
        assertEquals(ids("abcdef"), DroppedSongs(queue("cad")) { it.id in "cd" }.placed(ids("abef"), ids("abcdef")))
        assertEquals("one put in by hand stays behind its song", ids("abxc"), DroppedSongs(queue("bac")) { it.id == "b" }.placed(ids("axc"), ids("abc")))
        assertEquals(ids("ba"), DroppedSongs(queue("ab")) { true }.placed(emptyList(), ids("ba")))
    }

    @Test fun nothingHiddenMeansNothingToPutBack() {
        assertTrue(DroppedSongs(queue("abc")) { false }.missingFrom(ids("abc")).isEmpty())
        assertTrue(DroppedSongs(emptyList()) { true }.missingFrom(emptyList()).isEmpty())
    }
}

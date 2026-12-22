package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentDraftTest {
    private fun song(id: String) = Song(id, "Title $id", "Artist", "", "", 180)
    private val here = CommentTarget.at(song("a"), ServerType.SOUNDCLOUD, 42_000)
    private val next = CommentTarget.at(song("b"), ServerType.SOUNDCLOUD, 1_000)

    @Test fun aCommentStaysWithTheSongAndMomentItsFirstLetterWasWrittenAt() {
        val begun = CommentDraft().write("l", here)
        assertEquals(here, begun.target)
        assertEquals(CommentDraft("love this", here), begun.write("love", here.copy(atMs = 45_000)).write("love this", next))
        assertTrue(begun.write("love this", next).ready)
        // a song that takes no comments came next
        assertEquals(CommentDraft("lo", here), begun.write("lo", null))
    }

    @Test fun emptyTextLetsGoOfTheSong() {
        assertEquals(CommentDraft(), CommentDraft().write("l", here).write("", next))
        assertEquals(next, CommentDraft().write("l", here).write("", next).write("w", next).target)
    }

    @Test fun nothingIsReadyWithoutTextOrSomewhereToPostIt() {
        assertFalse(CommentDraft().ready)
        assertEquals(CommentDraft(), CommentDraft().write("l", null))
        assertFalse(CommentDraft().write("  ", here).ready)
    }

    @Test fun oneOnItsWayDoesNotChange() {
        val sending = CommentDraft("hello", here, sending = true)
        assertFalse(sending.ready)
        assertEquals(sending, sending.write("hello again", next))
        assertEquals(sending, sending.moveTo(CommentTarget.at(song("a"), ServerType.YOUTUBE_MUSIC, 0)))
    }

    @Test fun anotherServiceTakesItAlongButOnlyForTheSameSong() {
        val draft = CommentDraft().write("hello", here)
        val video = CommentTarget.at(song("a"), ServerType.YOUTUBE_MUSIC, 50_000)
        assertEquals(video, draft.moveTo(video).target)
        assertEquals(here, draft.moveTo(here.copy(atMs = 50_000)).target)
        assertEquals(here, draft.moveTo(CommentTarget.at(song("b"), ServerType.YOUTUBE_MUSIC, 0)).target)
        assertNull(CommentDraft().moveTo(video).target)
    }

    @Test fun onlyServicesWithTimedCommentsGetAMoment() {
        assertEquals(0, CommentTarget.at(song("a"), ServerType.SOUNDCLOUD, -500).atMs)
        assertEquals(-1, CommentTarget.at(song("a"), ServerType.YOUTUBE_MUSIC, 42_000).atMs)
        assertTrue(here.sameAs(song("a"), ServerType.SOUNDCLOUD))
        assertFalse(here.sameAs(song("a"), ServerType.YOUTUBE_MUSIC) || here.sameAs(song("b"), ServerType.SOUNDCLOUD) || here.sameAs(song("a"), null))
    }
}

package com.aurora.music.data.tuning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TuningDraftsTest {
    private val drafts = TuningDrafts()
    private val saved = TuningProjectCodec.create("Headphones", 1)
    private val edited = saved.copy(notes = "new pads")
    private val another = TuningProjectCodec.create("Another", 2)

    @Test fun editsComeBackWithTheirUndoStepsUntilTheyAreSaved() {
        drafts.keep(edited, saved, listOf(saved))
        assertEquals(TuningDrafts.Draft(edited, listOf(saved)), drafts[saved])
        assertNull(drafts[another])
        drafts.keep(edited, edited, listOf(saved))
        assertNull(drafts[saved])
    }

    @Test fun takingAnEditBackLeavesNothingToKeep() {
        drafts.keep(edited, saved, listOf(saved))
        drafts.keep(saved, saved, emptyList())
        assertNull(drafts[saved])
    }

    @Test fun leavingWithoutSavingForgetsTheEdits() {
        drafts.keep(edited, saved, listOf(saved))
        drafts.forget(saved.id)
        assertNull(drafts[saved])
    }

    @Test fun editsThatWereSavedAfterThePageWasLeftAreNotUnsaved() {
        drafts.keep(edited, saved, listOf(saved))
        val arrived = TuningProjectCodec.decodeProject(TuningProjectCodec.encodeProject(edited.copy(updatedAtMs = 5))).getOrThrow()
        assertNull(drafts[arrived])
        assertEquals(edited, drafts[arrived.copy(notes = "old pads")]?.project)
    }

    @Test fun aNewNameFromTheListReachesTheDraftToo() {
        drafts.keep(edited, saved, listOf(saved))
        drafts.rename(saved.id, "Speakers")
        assertEquals(edited.copy(name = "Speakers"), drafts[saved.copy(name = "Speakers")]?.project)
        drafts.rename(another.id, "Nothing")
        assertNull(drafts[another])
    }
}

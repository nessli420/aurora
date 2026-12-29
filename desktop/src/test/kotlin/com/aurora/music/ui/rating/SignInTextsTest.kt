package com.aurora.music.ui.rating

import org.junit.Assert.assertEquals
import org.junit.Test

class SignInTextsTest {
    @Test fun everyEndOfTheSignInHasItsOwnPage() {
        assertEquals(listOf("Almost done", "Connected to MusicBrainz", "Not connected"), listOf(null, true, false).map { signInPage(it).title })
        assertEquals(3, listOf(null, true, false).map { signInPage(it).text }.toSet().size)
        assertEquals(setOf("Open Aurora"), listOf(null, true, false).map { signInPage(it).open }.toSet())
    }
}

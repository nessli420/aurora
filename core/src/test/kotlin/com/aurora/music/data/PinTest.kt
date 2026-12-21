package com.aurora.music.data

import com.aurora.music.model.Playlist
import org.junit.Assert.assertEquals
import org.junit.Test

class PinTest {
    private fun shown(pin: Pin, vararg playlists: Playlist) = listOf(pin).current(playlists.toList()) { "$it songs" }.single()

    @Test fun aPinnedPlaylistShowsWhatItIsNow() {
        val pin = Pin("a", "playlist", "Old", "19 songs", "old.jpg", "s")
        assertEquals(Pin("a", "playlist", "New", "3 songs", "new.jpg", "s"), shown(pin, Playlist("a", "New", "", "new.jpg", 3)))
        assertEquals("an unknown count or cover keeps the stored one", pin.copy(title = "New"), shown(pin, Playlist("a", "New", "", "", -1)))
        assertEquals(pin, shown(pin))
        assertEquals("an album with the same id is something else", pin.copy(kind = "album"), shown(pin.copy(kind = "album"), Playlist("a", "New", "", "", 3)))
    }
}

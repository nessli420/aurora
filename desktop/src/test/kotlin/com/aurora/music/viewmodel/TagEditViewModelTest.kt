package com.aurora.music.viewmodel

import com.aurora.music.data.AudioTags
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TagEditViewModelTest {
    @Volatile private var hiccup = false

    @get:Rule val library = ServerLibrary({ Session(it, "bob", "", "token", ServerType.JELLYFIN, userId = "u1") }) { url ->
        if (hiccup || url.encodedPath != "/Users/u1/Items/s1") null
        else """{"Id":"s1","Type":"Audio","Name":"Night Signal","Artists":["Aurora"],"Album":"Signals","AlbumArtist":"Aurora","Genres":["Ambient"]}"""
    }

    private suspend fun TagEditViewModel.loaded() = withTimeout(10_000) { state.first { !it.loading } }

    // a form with only the title, artist and album would send the song's genres as an empty list
    @Test fun aServerSongWhoseTagsCantBeReadIsNotOfferedForEditing() = library.with(::TagEditViewModel) { model ->
        hiccup = true
        model.load("s1")
        val failed = model.loaded()
        assertTrue(failed.failed)
        assertEquals(AudioTags(), failed.tags)
        hiccup = false
        model.load("s1")
        val retried = model.loaded()
        assertFalse(retried.failed)
        assertEquals("Ambient", retried.tags.genre)
        assertEquals("s1", retried.songId)
    }
}

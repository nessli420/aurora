package com.aurora.music.desktop.player

import com.aurora.music.mix.MixClip
import com.aurora.music.mix.MixCommand
import com.aurora.music.mix.MixController
import com.aurora.music.mix.MixPlaybackState
import com.aurora.music.mix.MixProject
import com.aurora.music.ui.shell.ShellPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MixControlsTest {
    // everything follows a change at once, so that no start or stop is overlooked
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val mix = MixController()
    private val controls = MixControls(mix, scope)
    private val player = song("old").let { ShellPlayer(PlayerUiState(current = it, queue = listOf(it), speed = 1.5f, pitch = 3)) }
    private val controlled = controls.over(MutableStateFlow(player))
    private val sent = mutableListOf<MixCommand>().also { sent -> scope.launch { mix.commands.collect { sent += it } } }

    @After fun tearDown() = scope.cancel()

    private fun mixPlays(playing: Boolean) {
        mix.activeProject = MixProject("m", "Night drive", listOf(MixClip(song = song("one").copy(durationSec = 100))))
        mix.state.value = MixPlaybackState("m", playing, positionSec = 25f)
    }

    @Test fun theKeysBelongToAMixThatWasHeardLast() {
        assertSame(player, controlled.value)
        assertFalse(controls.heard)
        mixPlays(true)
        assertTrue(controls.heard)
        val shown = controlled.value.state.value
        assertTrue(shown.isPlaying)
        assertEquals(1f to 0, shown.speed to shown.pitch)
        assertEquals("Night drive", shown.current.title)
        assertEquals(100, shown.durationSec)
        assertEquals(25f, shown.positionSec, 0f)
        controlled.value.play()
        controlled.value.next()
        assertTrue("it plays already and has no next song, got $sent", sent.isEmpty())
        controlled.value.pause()
        controlled.value.seekTo(0.5f)
        controls.togglePlay(player)
        assertEquals(listOf(MixCommand.Toggle, MixCommand.Seek(50f), MixCommand.Toggle), sent)

        mixPlays(false)
        assertTrue("paused, but still what was heard last", controls.heard)
        controlled.value.play()
        assertEquals(4, sent.size)
        assertEquals("the old queue stays out of it", emptyList<String>(), player.calls)
    }

    @Test fun thePlayerHasTheKeysBackOnceItPlaysOrTheMixIsGone() {
        mixPlays(true)
        player.state.value = player.state.value.copy(isPlaying = true)
        mixPlays(false)
        assertSame(player, controlled.value)
        assertFalse(controls.heard)
        controls.togglePlay(player)
        assertEquals(listOf("togglePlay"), player.calls)

        // picked up again in the studio, and stopped there
        mixPlays(true)
        assertEquals("Night drive", controlled.value.state.value.current.title)
        mix.state.value = MixPlaybackState()
        assertFalse(controls.heard)
        assertSame(player, controlled.value)
        controls.togglePlay(player)
        assertEquals(listOf("togglePlay", "togglePlay"), player.calls)
        assertTrue(sent.isEmpty())
    }
}

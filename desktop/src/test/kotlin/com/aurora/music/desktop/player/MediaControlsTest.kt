package com.aurora.music.desktop.player

import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.natives.MediaSession
import com.aurora.music.desktop.natives.SmtcButton
import com.aurora.music.desktop.natives.SmtcRepeat
import com.aurora.music.desktop.natives.SmtcStatus
import com.aurora.music.ui.shell.ShellPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class MediaControlsTest {
    private class Session : MediaSession {
        val titles = CopyOnWriteArrayList<String?>()
        @Volatile var status: SmtcStatus? = null
        override fun metadata(title: String?, artist: String?, album: String?, albumArtist: String?, thumbnail: ByteArray?): Boolean = titles.add(title)
        override fun status(status: SmtcStatus): Boolean { this.status = status; return true }
        override fun timeline(positionMs: Long, durationMs: Long) = true
        override fun buttons() = true
        override fun shuffle(enabled: Boolean) = true
        override fun repeat(mode: SmtcRepeat) = true
        override fun close() = Unit
    }

    private fun player(id: String, playing: Boolean) = song(id).let { ShellPlayer(PlayerUiState(current = it, queue = listOf(it), isPlaying = playing)) }

    // the controls look at the player twice a second
    private fun soon(condition: () -> Boolean) = eventually(10_000, condition)

    @Test fun aSecondPressOfThePlayKeyUndoesTheFirst() {
        val here = player("here", playing = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = Session()
        lateinit var keys: MediaSession.Callbacks
        val controls = MediaControls(here, scope) { null }
        try {
            controls.attach(MutableStateFlow<PlayerController>(here), onRaise = {}) { keys = it; session }
            soon { session.status == SmtcStatus.PLAYING }
            keys.onToggle()
            soon { !here.state.value.isPlaying }
            keys.onToggle()
            soon { here.state.value.isPlaying }
            assertEquals(listOf("togglePlay", "togglePlay"), here.calls.toList())
        } finally {
            controls.close()
            scope.cancel()
        }
    }

    @Test fun mediaKeysAndTheirDisplayFollowTheDeviceBeingControlled() {
        val here = player("here", playing = false)
        val there = player("there", playing = true)
        val active = MutableStateFlow<PlayerController>(here)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = Session()
        lateinit var keys: MediaSession.Callbacks
        val controls = MediaControls(here, scope) { null }
        try {
            controls.attach(active, onRaise = {}) { keys = it; session }
            soon { session.titles.lastOrNull() == "Title here" && session.status == SmtcStatus.PAUSED }

            active.value = there
            soon { session.titles.lastOrNull() == "Title there" && session.status == SmtcStatus.PLAYING }
            keys.onButton(SmtcButton.PAUSE)
            soon { !there.state.value.isPlaying }
            keys.onButton(SmtcButton.NEXT)
            soon { "next" in there.calls }
            assertTrue("this computer's paused queue stays out of it, got ${here.calls}", here.calls.isEmpty())

            active.value = here
            soon { session.titles.lastOrNull() == "Title here" }
            keys.onButton(SmtcButton.PLAY)
            soon { here.state.value.isPlaying }
            assertEquals(listOf("togglePlay", "next"), there.calls.toList())
        } finally {
            controls.close()
            scope.cancel()
        }
    }
}

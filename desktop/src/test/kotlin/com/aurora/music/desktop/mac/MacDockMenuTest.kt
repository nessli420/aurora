package com.aurora.music.desktop.mac

import com.aurora.music.data.PlayEvent
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.model.Song
import com.aurora.music.ui.shell.ShellPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.EventQueue
import java.awt.PopupMenu
import java.awt.Taskbar
import java.awt.event.ActionEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MacDockMenuTest {
    private fun play(id: String, origin: String? = null) = PlayEvent(id, "Song $id", "Artist", "", "", "", "", 200, 1, origin = origin)
    private val song = Song("now", "Now", "Someone", "", "", 200)

    @Test fun recentSongsComeOnceAndWithoutTheOneThatPlays() {
        val history = listOf(play("now"), play("a"), play("b"), play("a"), play("x", origin = "spotify"), play("c"), play("d"), play("e"), play("f"))
        assertEquals(listOf("a", "b", "c", "d", "e"), DockEntries.of(PlayerUiState(current = song), history).recent.map { it.songId })
        assertEquals(null, DockEntries.of(PlayerUiState(), history).playing)
        assertFalse(DockEntries.of(PlayerUiState(current = song, isMix = true), history).skips)
    }

    @Test fun macosShowsTheMenuAndASongInItPlays() {
        assumeTrue(HostPlatform.isMac)
        val menu = PopupMenu()
        val played = mutableListOf<String>()
        EventQueue.invokeAndWait {
            Taskbar.getTaskbar().menu = menu
            // filled twice, as it is whenever the song changes
            repeat(2) { fillDockMenu(menu, DockEntries.of(PlayerUiState(current = song), listOf(play("a"))), ShellPlayer()) { played += it.songId } }
        }
        val titles = dockTitles()
        assertEquals(8, titles.size)
        assertEquals("Now · Someone", titles.first())
        assertEquals("Song a · Artist", titles.last())
        val last = menu.getItem(menu.itemCount - 1)
        last.actionListeners.forEach { it.actionPerformed(ActionEvent(last, ActionEvent.ACTION_PERFORMED, "")) }
        assertEquals(listOf("a"), played)
    }

    // what appkit itself is handed when the dock icon is right-clicked
    private fun dockTitles(): List<String> {
        val titles = mutableListOf<String>()
        val done = CountDownLatch(1)
        ObjC.onMain {
            val app = ObjC.msg(ObjC.cls("NSApplication"), "sharedApplication")!!
            val menu = ObjC.msg(ObjC.msg(app, "delegate")!!, "applicationDockMenu:", app)!!
            for (i in 0 until ObjC.msgLong(menu, "numberOfItems")) {
                titles += ObjC.msg(ObjC.msg(ObjC.msg(menu, "itemAtIndex:", i)!!, "title")!!, "UTF8String")!!.getString(0, "UTF-8")
            }
            done.countDown()
        }
        check(done.await(5, TimeUnit.SECONDS))
        return titles
    }
}

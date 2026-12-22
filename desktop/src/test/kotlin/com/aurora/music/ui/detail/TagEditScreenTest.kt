package com.aurora.music.ui.detail

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aurora.music.data.AudioTags
import com.aurora.music.data.Session
import com.aurora.music.desktop.audio.decode.TestAssets
import com.aurora.music.desktop.audio.decode.taggedFlac
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.ui.screens.detail.TagEditScreen
import com.aurora.music.ui.settings.general.FakePlayer
import com.aurora.music.ui.settings.general.GeneralSettingsScene
import com.aurora.music.ui.testing.edt
import com.aurora.music.viewmodel.TagEditState
import com.aurora.music.viewmodel.TagEditViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

class TagEditScreenTest {
    @get:Rule val temp = TemporaryFolder()

    private val writing = CompletableDeferred<Unit>()
    private val written = CompletableDeferred<Unit>()
    private var shown by mutableStateOf(true)
    private var left = 0
    private val messages = ArrayList<String>()

    private fun saving(name: String, meanwhile: (GeneralSettingsScene) -> Unit) {
        val music = temp.newFolder("Music")
        val cover = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(6, 6, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        val song = File(music, "song.flac").apply {
            writeBytes(taggedFlac(TestAssets.file("lowbits-24.flac").readBytes(), listOf("TITLE=Old", "ARTIST=Aurora"), cover))
        }
        val state = TagEditState(loading = false, songId = "s1", path = song.path, localFile = true, tags = AudioTags(title = "New", artist = "Aurora"))
        val player = object : PlayerController by FakePlayer() {
            override suspend fun <T> releasingFile(path: String, block: suspend () -> T): T {
                writing.complete(Unit)
                written.await()
                return block()
            }
        }
        GeneralSettingsScene(name, height = 1100, seed = { desktopSettings.addMusicFolder(music.path); folderLibrary.refresh() }) {
            CompositionLocalProvider(LocalPlayer provides player) {
                if (shown) TagEditScreen(PaddingValues(), state, onEdit = {}, onMatch = {}, onApplyMatch = {}, onIdentify = null,
                    onBack = { left++ }, confirm = { messages += it })
            }
        }.use { scene ->
            scene.await(read = { folderLibrary.songs.map { it.title } }) { it == listOf("Old") }
            scene.shot()
            // the save button is the lowest thing on the page that reacts
            for (y in scene.height - 20 downTo 300 step 20) if (!writing.isCompleted) scene.click(scene.width / 2f, y.toFloat())
            assertTrue("The page saves", writing.isCompleted)
            meanwhile(scene)
            written.complete(Unit)
            scene.await(read = { folderLibrary.songs.map { it.title } }) { it == listOf("New") }
            scene.settle(200)
        }
    }

    @Test fun aTrackOfACueSheetIsNotTheWholeAlbumFile() {
        val music = temp.newFolder("Music")
        File(music, "Concerto.wav").writeBytes(wavBytes(44_100, 2, 16, 44_100 * 30) { frame, _ -> frame % 64 })
        File(music, "Concerto.cue").writeText("FILE \"Concerto.wav\" WAVE\n  TRACK 01 AUDIO\n    TITLE \"Moderato\"\n    INDEX 01 00:00:00\n" +
            "  TRACK 02 AUDIO\n    TITLE \"Andante\"\n    INDEX 01 00:12:00\n")
        GeneralSettingsScene("tag-edit-cue", seed = {
            sessionReady.first { it != null }
            applySession(Session.local())
            desktopSettings.addMusicFolder(music.path)
            folderLibrary.refresh()
        }) {}.use { scene ->
            val track = scene.await(read = { folderLibrary.songs }) { it.size == 2 }.single { it.title == "Andante" }
            val editor = edt { TagEditViewModel(scene.container).also { it.load(track.id) } }
            val state = scene.await(read = { editor.state.value }) { !it.loading }
            assertFalse(state.localFile)
        }
    }

    @Test fun savingTagsClosesThePageOnce() {
        saving("tag-edit-save") { assertEquals(0, left) }
        assertEquals(1, left)
        assertEquals(1, messages.size)
    }

    @Test fun leavingThePageWhileItSavesKeepsTheEditAndClosesNothingElse() {
        saving("tag-edit-leave") { scene ->
            edt { shown = false }
            scene.settle(200)
        }
        assertEquals(0, left)
        assertEquals("The listener still hears how it went", 1, messages.size)
    }
}

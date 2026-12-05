package com.aurora.music.desktop.player

import com.aurora.music.data.SpokenPlayback
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.DesktopPlaybackEngine
import com.aurora.music.desktop.audio.EnginePhase
import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.await
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenChapter
import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executors

class SpokenPlaybackIntegrationTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun resumesInTheSecondFileAndCanSeekToAChapterInTheFirstWhilePaused() {
        val container = DesktopContainer(DesktopPaths(folder.newFolder("roaming"), folder.newFolder("local")))
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val engine = DesktopPlaybackEngine(FakeBackend(speed = 1.0))
        val player = runBlocking(dispatcher) {
            withTimeout(10_000) { container.sessionReady.first { it != null } }
            container.applySession(container.authenticator.local())
            DesktopPlayer(engine, container.playerDependencies().copy(scope = scope))
        }
        try {
            val audio = wavBytes(48_000, 2, 16, 48_000 * 8) { frame, _ -> frame % 1_000 }
            val files = (0..1).map { i ->
                val file = folder.newFile("part$i.wav").also { it.writeBytes(audio) }
                val start = 8_000L * i
                Song("file$i", "Part $i", "Author", "Book", "", 8, streamUrl = file.toURI().toString(),
                    spokenPart = SpokenPart("book", start, 8_000, listOf(SpokenChapter("Chapter $i", start + 1_200)),
                        resumeMs = 11_500, totalDurationMs = 16_000))
            }
            runBlocking(dispatcher) { player.playCollection("album", "book", files, null, files.size) }
            engine.await { it.current?.song?.id == "file1" && it.isPlaying && it.positionMs >= 3_500 }
            engine.pause()
            engine.await { !it.playWhenReady }
            val chapter = SpokenPlayback.chapters(files, files.last()).first()
            runBlocking(dispatcher) { player.seekChapter(chapter.target) }
            val sought = engine.await { it.current?.song?.id == "file0" && it.phase == EnginePhase.READY && it.positionMs == 1_200L }
            assertFalse(sought.playWhenReady)
            engine.play()
            assertEquals("file0", engine.await { it.isPlaying && it.positionMs > 1_250 }.current?.song?.id)
        } finally {
            runBlocking(dispatcher) { player.close() }
            scope.cancel()
            dispatcher.close()
            container.closeAndJoin()
        }
    }
}

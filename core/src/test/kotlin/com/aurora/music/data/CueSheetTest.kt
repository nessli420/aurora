package com.aurora.music.data

import com.aurora.music.model.Song
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CueSheetTest {
    private val sheet = """
        REM GENRE Classical
        REM DATE 1991
        REM REPLAYGAIN_ALBUM_GAIN -4.20 dB
        REM REPLAYGAIN_ALBUM_PEAK 0.98
        PERFORMER "Piers Lane"
        TITLE "Romantic Piano Concerto - 1"
        FILE "Romantic Piano Concerto.wav" WAVE
          TRACK 01 AUDIO
            TITLE "Concerto in E: I. Moderato"
            PERFORMER "Moszkowski"
            REM REPLAYGAIN_TRACK_GAIN -3.10 dB
            REM REPLAYGAIN_TRACK_PEAK 0.75
            INDEX 01 00:00:00
          TRACK 02 AUDIO
            TITLE "Concerto in E: II. Andante"
            INDEX 00 14:58:50
            INDEX 01 15:00:00
          TRACK 03 AUDIO
            TITLE "Concerto in E: III. Scherzo"
            INDEX 01 23:30:37
    """.trimIndent()

    private val whole = Song(
        id = "77", title = "Romantic Piano Concerto - 1", artist = "Moritz Moszkowski", album = "Romantic Piano Concerto - 1",
        artworkUrl = "content://art/5", durationSec = 4343, streamUrl = "content://media/external/audio/media/77", albumId = "5",
        suffix = "flac", path = "/storage/emulated/0/Music/Hyperion/Romantic Piano Concerto.flac",
    )

    @Test fun readsTheAlbumAndEveryTrackStart() {
        val cue = CueSheets.parse(sheet)
        assertEquals("Romantic Piano Concerto - 1", cue.title)
        assertEquals("Piers Lane", cue.performer)
        assertEquals(1991, cue.year)
        assertEquals("Classical", cue.genre)
        assertEquals(-4.2f, cue.albumGainDb)
        assertEquals(0.98f, cue.albumPeak)
        assertEquals(listOf(0L, 900_000L, 1_410_493L), cue.tracks.map { it.startMs })
        assertEquals("Moszkowski", cue.tracks[0].performer)
        assertEquals(-3.1f, cue.tracks[0].gainDb)
        assertEquals(0.75f, cue.tracks[0].peak)
    }

    @Test fun anAlbumFileBecomesItsTracksPlayedAsRanges() {
        val parts = CueSheets.split(listOf(whole), mapOf(CueSheets.dirKey("/storage/emulated/0/Music/Hyperion") to listOf(CueSheets.parse(sheet))))
        assertEquals(3, parts.size)
        val (first, second, last) = parts.map { it.song }
        assertEquals("Concerto in E: I. Moderato", first.title)
        assertEquals("Moszkowski", first.artist)
        assertEquals("Piers Lane", second.artist)
        assertEquals(900, first.durationSec)
        assertEquals(CueClip(whole.streamUrl, 900_000, 1_410_493), CueClip.of(second.streamUrl))
        assertEquals(CueClip(whole.streamUrl, 1_410_493, null), CueClip.of(last.streamUrl))
        assertEquals(4343 - 1410, last.durationSec)
        assertEquals("5", second.albumId)
        assertEquals(listOf(1, 2, 3), parts.map { it.position })
        assertTrue(parts.all { it.whole.id == "77" && it.song.path == whole.path })
    }

    @Test fun oneTrackPerFileLeavesTheLibraryAlone() {
        val split = """
            FILE "01.flac" WAVE
              TRACK 01 AUDIO
                INDEX 01 00:00:00
            FILE "02.flac" WAVE
              TRACK 02 AUDIO
                INDEX 01 00:00:00
        """.trimIndent()
        val songs = listOf("01", "02").map { whole.copy(id = it, path = "/m/a/$it.flac") }
        assertTrue(CueSheets.split(songs, mapOf(CueSheets.dirKey("/m/a") to listOf(CueSheets.parse(split)))).isEmpty())
    }

    @Test fun folderKeysIgnoreTrailingSlashesAndCase() {
        val parts = CueSheets.split(listOf(whole), mapOf(CueSheets.dirKey("/storage/emulated/0/MUSIC/Hyperion/") to listOf(CueSheets.parse(sheet))))
        assertEquals(3, parts.size)
    }

    @Test fun windowsCodepageSheetsStillRead() {
        val bytes = "TITLE \"Caf\u00e9\"".toByteArray(charset("windows-1252"))
        assertEquals("Caf\u00e9", CueSheets.parse(bytes).title)
        assertEquals("Caf\u00e9", CueSheets.parse("\uFEFFTITLE \"Caf\u00e9\"".toByteArray()).title)
    }

    @Test fun oldSheetsReadInTheCodePageOfTheAppsLanguage() {
        for ((language, page, text) in listOf(
            Triple("ru", "windows-1251", "\u041f\u043e\u0441\u043b\u0435\u0434\u043d\u0438\u0439 \u0433\u0435\u0440\u043e\u0439"),
            Triple("pl", "windows-1250", "\u017b\u00f3\u0142\u0107"),
            Triple("tr", "windows-1254", "\u015eark\u0131"),
            Triple("ja", "windows-31j", "\u590f\u306e\u6b4c"),
            Triple("ko", "x-windows-949", "\ub178\ub798"),
            Triple("zh-CN", "GB18030", "\u6b4c\u66f2"),
            Triple("zh-TW", "Big5", "\u6b4c\u66f2"),
            Triple("de", "windows-1252", "Gr\u00fc\u00dfe"),
        )) assertEquals(language, text, legacyText(text.toByteArray(charset(page)), Locale.forLanguageTag(language)))
        // no japanese text ends in the middle of a character, so this one comes from somewhere else
        assertEquals("Caf\u00e9", legacyText("Caf\u00e9".toByteArray(charset("windows-1252")), Locale.JAPANESE))
    }

    @Test fun aSheetThatStartsOverAtTrackOneKeepsItsTracksApart() {
        val twice = """
            FILE "whole.flac" WAVE
              TRACK 01 AUDIO
                TITLE "One"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Two"
                INDEX 01 01:00:00
              TRACK 01 AUDIO
                TITLE "Three"
                INDEX 01 02:00:00
        """.trimIndent()
        val songs = listOf(whole.copy(path = "/m/a/whole.flac"))
        val parts = CueSheets.split(songs, mapOf(CueSheets.dirKey("/m/a") to listOf(CueSheets.parse(twice))))
        assertEquals(listOf("One", "Two", "Three"), parts.map { it.song.title })
        assertEquals(listOf("${whole.id}-cue-1-1", "${whole.id}-cue-2", "${whole.id}-cue-1"), parts.map { it.song.id })
        // the third track starts after the end, so it isn't there to take the name
        val short = CueSheets.split(songs.map { it.copy(durationSec = 90) }, mapOf(CueSheets.dirKey("/m/a") to listOf(CueSheets.parse(twice))))
        assertEquals(listOf("${whole.id}-cue-1", "${whole.id}-cue-2"), short.map { it.song.id })
        val sheet = mapOf(CueSheets.dirKey("/m/a") to listOf(CueSheets.parse(twice.replace("One", "zebra"))))
        assertEquals(listOf("${whole.id}-cue-1", "${whole.id}-cue-2", "${whole.id}-cue-1-3"), CueSheets.split(songs, sheet, byTitle = true).map { it.song.id })
    }

    @Test fun clipUrlsRoundTripAndPlainUrlsAreNotClips() {
        val clip = CueClip("file:///C:/Music/a.flac", 61_234, 120_000)
        assertEquals("file:///C:/Music/a.flac#t=61.234,120.000", clip.url)
        assertEquals(clip, CueClip.of(clip.url))
        assertNull(CueClip.of("file:///C:/Music/a.flac"))
        assertEquals("file:///C:/Music/a.flac", CueClip.source(clip.url))
        assertEquals("", CueClip.mark("file:///C:/Music/a.flac"))
        assertEquals(2, listOf(clip, clip.copy(startMs = 0)).map { CueClip.mark(it.url) }.distinct().size)
    }

    @Test fun aTrackTakesOnlyItsOwnFramesOfTheAlbumFile() {
        val clip = CueClip("file:///a.flac", 1_000, 2_000)
        // blocks of a tenth of a second, given the time they start at
        fun frames(clip: CueClip, atMs: Long) = clip.framesOf(atMs * 1000, 4_800, 48_000)
        assertTrue(frames(clip, 0).isEmpty())
        assertTrue(frames(clip, 900).isEmpty())
        assertEquals(2_400 until 4_800, frames(clip, 950))
        assertEquals(0 until 4_800, frames(clip, 1_500))
        assertEquals(0 until 2_400, frames(clip, 1_950))
        assertTrue(frames(clip, 2_000).isEmpty())
        assertTrue(frames(clip, 60_000).isEmpty())
        // the last track plays to the end of the file
        assertEquals(0 until 4_800, frames(clip.copy(endMs = null), 60_000))
        // a block around a whole short track
        assertEquals(480 until 960, CueClip("file:///a.flac", 10, 20).framesOf(0, 4_800, 48_000))
    }
}

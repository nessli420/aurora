package com.aurora.music.data

import com.aurora.music.data.YouTubeSearchMatch.Candidate
import com.aurora.music.data.YouTubeSearchMatch.Source
import org.junit.Assert.*
import org.junit.Test

class YouTubeSearchMatchTest {
    private fun song(id: String, title: String, artist: String, seconds: Int) = Candidate(id, title, artist, seconds)

    @Test fun theNamedSongBeatsAnotherSongOfACloserLength() {
        val ranked = YouTubeSearchMatch.rank("Try 6o", 180, listOf(
            song("other", "Try", "Someone Else", 180),
            song("right", "Try", "6o", 183),
        ))
        assertEquals("right", ranked.first().videoId)
    }

    @Test fun aCoverOrLiveTakeComesAfterTheStudioSong() {
        val ranked = YouTubeSearchMatch.rank("Try 6o", 180, listOf(
            song("live", "Try (Live)", "6o", 181),
            song("cover", "Try - Cover", "6o", 180),
            song("studio", "Try", "6o", 184),
        ))
        assertEquals("studio", ranked.first().videoId)
    }

    @Test fun aKaraokeVersionNamingBothArtistsLosesToTheSongThatNamesOne() {
        val ranked = YouTubeSearchMatch.rank("Try 6o Second Singer", 200, listOf(
            song("karaoke", "Try (Originally Performed by 6o & Second Singer) [Karaoke Version]", "Sing Along", 200),
            song("song", "Try", "6o", 201),
        ))
        assertEquals("song", ranked.first().videoId)
    }

    @Test fun aLoopOrAnExtendedCutComesAfterTheSong() {
        val ranked = YouTubeSearchMatch.rank("Try 6o", 0, listOf(
            song("hours", "Try (10 Hours)", "6o", 36_000),
            song("loop", "Try Looped", "6o", 3_600),
            song("studio", "Try", "6o", 184),
        ))
        assertEquals("studio", ranked.first().videoId)
    }

    @Test fun aLiveStreamWithoutALengthIsNotTheSong() {
        // NewPipe gives -1 for a stream that never ends
        val stream = song("stream", "6o - Try radio", "6o", -1)
        assertEquals("song", YouTubeSearchMatch.rank("Try 6o", 180, listOf(stream, song("song", "Try", "6o", 200))).first().videoId)
        assertEquals(emptyList<Candidate>(), YouTubeSearchMatch.rank("Try 6o", 180, listOf(stream), Source.VIDEOS))
    }

    @Test fun anotherBandsVersionOfALongTitleLosesToTheRightArtist() {
        val ranked = YouTubeSearchMatch.rank("Heart Shaped Box Of Sunday Rain Remastered 6o", 200, listOf(
            song("namesake", "Heart Shaped Box Of Sunday Rain", "Someone Else", 200),
            song("right", "Heart Shaped Box Of Sunday Rain", "6o", 203),
        ))
        assertEquals("right", ranked.first().videoId)
    }

    @Test fun aLiveSongTheListenerAskedForIsNotPushedDown() {
        val ranked = YouTubeSearchMatch.rank("Song Live Band", 200, listOf(
            song("studio", "Song", "Band", 300),
            song("live", "Song Live", "Band", 201),
        ))
        assertEquals("live", ranked.first().videoId)
    }

    @Test fun aLiveTakeOfTheRightLengthBeatsSongsThatOnlyShareAName() {
        val ranked = YouTubeSearchMatch.rank("Try 6o", 245, listOf(
            song("artist", "Something Else", "6o", 245),
            song("title", "Try", "Someone Else", 244),
            song("live", "Try (Live at the Hall)", "6o", 246),
        ))
        assertEquals("live", ranked.first().videoId)
    }

    @Test fun aKaraokeVersionOfTheRightLengthStaysBehindALongerCut() {
        val ranked = YouTubeSearchMatch.rank("Try 6o", 245, listOf(
            song("karaoke", "Try (Live Karaoke Version)", "6o", 245),
            song("cut", "Try", "6o", 290),
        ))
        assertEquals("cut", ranked.first().videoId)
    }

    @Test fun songResultsInAnotherScriptAreStillTriedByLength() {
        val ranked = YouTubeSearchMatch.rank("Mi Mi Mi Serebro", 191, listOf(
            song("far", "Ми Ми Ми", "Серебро", 260),
            song("near", "Ми Ми Ми", "Серебро", 190),
        ))
        assertEquals(listOf("near", "far"), ranked.map { it.videoId })
    }

    @Test fun plainVideosMustNameTheSongAndHaveItsLength() {
        val ranked = YouTubeSearchMatch.rank("Try 6o", 180, listOf(
            song("unrelated", "Top 10 songs to try", "Lists", 600),
            song("long", "6o - Try (1 hour loop)", "Loops", 3600),
            song("namesake", "Try", "Someone Else", 181),
            song("video", "6o - Try (Official Video)", "6o", 186),
        ), Source.VIDEOS)
        assertEquals(listOf("video"), ranked.map { it.videoId })
    }

    @Test fun aPlainVideoMayLeaveOutTheRemasterNoteAndFurtherArtists() {
        fun kept(query: String, seconds: Int, vararg videos: Candidate) = YouTubeSearchMatch.rank(query, seconds, videos.toList(), Source.VIDEOS).map { it.videoId }
        assertEquals(listOf("video", "vevo"), kept("Under Pressure - Remastered 2011 Queen, David Bowie", 248,
            song("video", "Queen - Under Pressure (Official Video)", "Queen Official", 250),
            song("vevo", "Queen - Under Pressure (Lyric Video)", "QueenVEVO", 252),
            song("namesake", "Under Pressure", "Someone Else", 248),
            song("cover", "Someone Else - Under Pressure (Official Video)", "Someone Else", 248)))
        assertEquals(listOf("right"), kept("Stay Zedd, Alessia Cara", 210,
            song("other song", "Zedd - Stay The Night (Official Video)", "Zedd", 211),
            song("half named", "Zedd & Alessia - Stay", "Zedd", 211),
            song("too long", "Zedd - Stay", "Zedd", 300),
            song("right", "Zedd - Stay (Official Music Video)", "Zedd", 212)))
        // guests in the title, in the ways the services and the uploads write them
        val stay = arrayOf(
            song("other song", "Zedd - Stay The Night ft. Hayley Williams", "ZeddVEVO", 211),
            song("cover", "Stay (feat. Alessia Cara) - Someone Else", "Someone Else", 210),
            song("alone", "Zedd - Stay (Official Music Video)", "ZeddVEVO", 212),
            song("both", "Zedd ft. Alessia Cara - Stay (Official Visualizer)", "Zedd", 211),
            song("topic", "Stay", "Zedd - Topic", 210))
        for (query in listOf("Stay (feat. Alessia Cara) Zedd, Alessia Cara", "Stay (with Alessia Cara) Zedd, Alessia Cara",
            "Stay [ft. Alessia Cara] Zedd", "Stay Zedd & Alessia Cara", "Stay (feat. Alessia Cara) Zedd & Alessia Cara"))
            assertEquals(query, setOf("alone", "both", "topic"), kept(query, 210, *stay).toSet())
        assertEquals(listOf("two of three"), kept("Song Band, Guest, Third", 200, song("two of three", "Band - Song ft. Guest", "Band", 201)))
        assertEquals("a name with an ampersand is still one artist's", listOf("right"), kept("The Boxer Simon & Garfunkel", 308,
            song("one of them", "Paul Simon - The Boxer (Official Audio)", "Paul Simon", 308),
            song("right", "Simon & Garfunkel - The Boxer (Audio)", "SimonGarfunkelVEVO", 309)))
        // a comma in the title is not one between artists
        assertEquals(listOf("right"), kept("Hello, Goodbye The Beatles", 208,
            song("namesake", "Hello", "Adele", 208),
            song("right", "The Beatles - Hello, Goodbye", "The Beatles", 209)))
    }

    @Test fun aVideoOfAnotherSongWithTheSameTitleIsNotPlayed() {
        val match = YouTubeSearchMatch.find("Try 6o", 180, { source ->
            if (source == Source.VIDEOS) listOf(song("namesake", "Try", "Someone Else", 180)) else emptyList()
        }, { "stream:$it" })
        assertNull(match)
    }

    @Test fun resultsNotOpenedInTheSongSearchCanStillOpenFromTheVideoSearch() {
        val opened = mutableListOf<String>()
        val match = YouTubeSearchMatch.find("Try 6o", 180, { source ->
            if (source == Source.SONGS) (1..6).map { song("s$it", "Try", "6o", 180 + it) }
            else listOf(song("s6", "6o - Try", "6o", 186))
        }, { id -> opened += id; if (id == "s6") "stream:$id" else null })
        assertEquals("s6", match?.candidate?.videoId)
        assertEquals(listOf("s1", "s2", "s3", "s4", "s6"), opened)
    }

    @Test fun aRefusedResultFallsThroughToTheNextOne() {
        val opened = mutableListOf<String>()
        val match = YouTubeSearchMatch.find("Try 6o", 180, { source ->
            if (source == Source.SONGS) listOf(song("blocked", "Try", "6o", 180), song("fine", "Try", "6o", 182)) else emptyList()
        }, { id -> opened += id; if (id == "fine") "stream:$id" else null })
        assertEquals("fine", match?.candidate?.videoId)
        assertEquals("stream:fine", match?.stream)
        assertEquals(listOf("blocked", "fine"), opened)
    }

    @Test fun anEmptySongSearchFallsBackToVideos() {
        val searched = mutableListOf<Source>()
        val match = YouTubeSearchMatch.find("Try 6o", 180, { source ->
            searched += source
            if (source == Source.VIDEOS) listOf(song("video", "6o - Try", "6o", 181)) else emptyList()
        }, { "stream:$it" })
        assertEquals(listOf(Source.SONGS, Source.VIDEOS), searched)
        assertEquals("video", match?.candidate?.videoId)
    }

    @Test fun aFailedSongSearchStillTriesVideosAndAVideoIsNotOpenedTwice() {
        val opened = mutableListOf<String>()
        val match = YouTubeSearchMatch.find("Try 6o", 180, { source ->
            if (source == Source.SONGS) throw java.io.IOException("bot check")
            listOf(song("a", "Try", "6o", 180), song("a", "Try", "6o", 180), song("b", "6o Try", "6o", 181))
        }, { id -> opened += id; null })
        assertNull(match)
        assertEquals(listOf("a", "b"), opened)
    }

    @Test fun onlyTheBestFewOfASearchAreOpened() {
        val opened = mutableListOf<String>()
        YouTubeSearchMatch.find("Try 6o", 180, { source ->
            if (source == Source.SONGS) (1..10).map { song("s$it", "Try", "6o", 180 + it) } else emptyList()
        }, { id -> opened += id; null })
        assertEquals(YouTubeSearchMatch.TRIES_PER_SOURCE, opened.size)
    }

    @Test fun aBlankQuerySearchesNothing() {
        assertNull(YouTubeSearchMatch.find("  ", 180, { error("no search") }, { "x" }))
    }
}

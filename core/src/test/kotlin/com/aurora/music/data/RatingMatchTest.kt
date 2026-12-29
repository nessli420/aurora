package com.aurora.music.data

import com.aurora.music.data.remote.RatingLookup
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// the files are answers musicbrainz really gave, cut down to what is read of them
class RatingMatchTest {
    private fun answer(name: String, kind: RatingKind = RatingKind.SONG): List<RatingCandidate> {
        val text = javaClass.getResourceAsStream("/musicbrainz/$name.json")!!.bufferedReader().use { it.readText() }
        val http = OkHttpClient.Builder().addInterceptor { Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200).message("").body(text.toResponseBody()).build() }.build()
        return runBlocking { RatingLookup(http, beforeRequest = {}).search(kind, "saved") }
    }
    private fun song(title: String, artist: String, album: String = "", sec: Int = 0) = RatingSubject(RatingKind.SONG, title, artist, album, sec)
    private fun RatingMatch.found() = (this as RatingMatch.Found).target.mbid.take(8)
    private fun RatingMatch.options() = (this as RatingMatch.Unclear).options

    @Test fun theStudioVersionWinsOverRemixesLiveVersionsAndTheVideo() {
        val all = answer("blinding-lights")
        for (subject in listOf(song("Blinding Lights", "The Weeknd", "After Hours", 200), song("Blinding Lights", "Weeknd", sec = 201), song("Blinding Lights", "The Weeknd")))
            assertEquals("1a67e215", rankRatings(subject, all).found())
        val target = (rankRatings(song("Blinding Lights", "The Weeknd", "After Hours", 200), all) as RatingMatch.Found).target
        assertEquals(listOf("Blinding Lights", "The Weeknd", "After Hours", ""), listOf(target.title, target.artist, target.album, target.note))
        assertEquals(2019, target.year)
    }

    @Test fun aWantedRemixIsThatRemix() {
        val all = answer("blinding-lights")
        assertEquals("ae75345a", rankRatings(song("Blinding Lights (Major Lazer Remix)", "The Weeknd", sec = 197), all).found())
        assertEquals("ae75345a", rankRatings(song("Blinding Lights - Major Lazer Remix", "The Weeknd, Major Lazer"), all).found())
        assertEquals("f55d5918", rankRatings(song("Blinding Lights (Instrumental)", "The Weeknd"), all).found())
        // one nobody listed is not swapped for another one
        assertTrue(rankRatings(song("Blinding Lights (Purple Disco Remix)", "The Weeknd"), all) is RatingMatch.Unclear)
    }

    @Test fun aSongInHundredsOfDjMixesIsStillTheSong() {
        val all = answer("one-more-time")
        assertEquals("60fa767a", rankRatings(song("One More Time", "Daft Punk", "Discovery", 320), all).found())
        assertEquals("60fa767a", rankRatings(song("One More Time", "Daft Punk"), all).found())
    }

    @Test fun aLengthThatFitsNothingAsks() {
        val options = rankRatings(song("One More Time", "Daft Punk", sec = 500), answer("one-more-time")).options()
        assertEquals("60fa767a", options.first().mbid.take(8))
        assertEquals(8, options.size)
    }

    @Test fun withoutTheAlbumTheLengthAndTheReleasesDecide() {
        val all = answer("hurt")
        assertEquals("25d8de5e", rankRatings(song("Hurt", "Johnny Cash", sec = 218), all).found())
        assertEquals("25d8de5e", rankRatings(song("Hurt", "Johnny Cash"), all).found())
        assertEquals(RatingMatch.Missing, rankRatings(song("Hurt", "Nine Inch Nails", sec = 373), all))
    }

    @Test fun anArtistInAnotherScriptIsFoundByTheOtherName() {
        assertEquals("79a8b80c", rankRatings(song("Lemon", "Kenshi Yonezu", "STRAY SHEEP", 255), answer("lemon")).found())
        val solo = made("solo", title = "The Boxer").copy(artist = "Paul Simon", artists = listOf("Paul Simon", "Simon, Paul"))
        assertEquals(RatingMatch.Missing, rankRatings(song("The Boxer", "Simon & Garfunkel", sec = 200), listOf(solo)))
    }

    @Test fun signsBetweenTheWordsDoNotMatter() {
        assertEquals("a", (rankRatings(song("Harbor - Main Title", "The Tides"), listOf(made("a", title = "Harbor: Main Title"))) as RatingMatch.Found).target.mbid)
        val divide = RatingCandidate(RatingKind.ALBUM, "divide", "÷", "Ed Sheeran", types = setOf("album"), releaseCount = 30)
        assertEquals("divide", (rankRatings(RatingSubject(RatingKind.ALBUM, "÷ (Deluxe)", "Ed Sheeran"), listOf(divide.copy(mbid = "plus", title = "+"), divide)) as RatingMatch.Found).target.mbid)
        assertEquals("primarytype:album AND artist:\"Ed Sheeran\"", narrowQuery(RatingSubject(RatingKind.ALBUM, "÷ (Deluxe)", "Ed Sheeran")))
    }

    // "overdubbed remix 1965" and "original stereo studio mix" are how the versions everybody knows are noted
    @Test fun aNoteOnTheUsualVersionDoesNotRuleItOut() {
        assertEquals("16b61caf", rankRatings(song("The Sound of Silence", "Simon & Garfunkel", "Sounds of Silence", 185), answer("sound-of-silence")).found())
        assertEquals("8aefa373", rankRatings(song("Yesterday - Remastered 2009", "The Beatles", "Help! (Remastered)", 125), answer("yesterday")).found())
        // the acoustic one is as long, and is only right when it is asked for
        assertEquals("ddfb4085", rankRatings(song("The Sound of Silence - Acoustic Version", "Simon & Garfunkel", sec = 187), answer("sound-of-silence")).found())
    }

    @Test fun aLiveRecordThatNeverSaysLive() {
        assertEquals("d550b70a", rankRatings(song("About a Girl", "Nirvana", "MTV Unplugged in New York", 217), answer("about-a-girl")).found())
    }

    @Test fun aLiveVersionIsNeverTakenForTheStudioOne() {
        val all = answer("bohemian-rhapsody-live")
        assertTrue(rankRatings(song("Bohemian Rhapsody - Remastered 2011", "Queen", "A Night at the Opera", 354), all) is RatingMatch.Unclear)
    }

    @Test fun aWantedLiveVersionIsLive() {
        val all = answer("bohemian-rhapsody-live")
        assertEquals("cc7867d1", rankRatings(song("Bohemian Rhapsody - Live at Knebworth", "Queen", sec = 280), all).found())
        val options = rankRatings(song("Bohemian Rhapsody (Live)", "Queen"), all).let { if (it is RatingMatch.Found) listOf(it.target) else it.options() }
        assertTrue(options.first().note.startsWith("live"))
    }

    @Test fun theAlbumWinsOverTheSingleOfTheSameName() {
        val all = answer("thriller", RatingKind.ALBUM)
        for (title in listOf("Thriller", "Thriller (Deluxe Edition)", "Thriller [2008 Remaster]"))
            assertEquals(title, "f32fab67", rankRatings(RatingSubject(RatingKind.ALBUM, title, "Michael Jackson"), all).found())
        assertEquals("3a7817b5", rankRatings(RatingSubject(RatingKind.ALBUM, "Thriller - Single", "Michael Jackson"), all).found())
        assertEquals(RatingMatch.Missing, rankRatings(RatingSubject(RatingKind.ALBUM, "Thriller", "Fall Out Boy"), all))
    }

    private fun made(id: String, note: String = "", sec: Int = 200, releases: Int = 1, title: String = "Harbor Lights", types: Set<String> = setOf("album"), album: String = "Low Water") =
        RatingCandidate(RatingKind.SONG, id, title, "The Tides", note = note, lengthSec = sec, releases = List(releases) { CandidateRelease(album, types) })

    @Test fun aSongFromALiveRecordIsLiveWithoutSayingSo() {
        val studio = made("studio", releases = 40)
        val stage = made("stage", "live, 1993: New York", releases = 3, types = setOf("album", "live"), album = "Unplugged")
        assertEquals("stage", (rankRatings(song("Harbor Lights", "The Tides", "Unplugged", 203), listOf(studio, stage)) as RatingMatch.Found).target.mbid)
        assertEquals("studio", (rankRatings(song("Harbor Lights", "The Tides", "Low Water", 203), listOf(studio, stage)) as RatingMatch.Found).target.mbid)
    }

    @Test fun twoVersionsNobodyMarkedAreAskedAboutAndTwinsAreNot() {
        assertEquals(listOf("a", "b"), rankRatings(song("Harbor Lights", "The Tides"), listOf(made("a", releases = 2), made("b", sec = 260))).options().map { it.mbid })
        assertTrue(rankRatings(song("Harbor Lights", "The Tides"), listOf(made("a", releases = 2), made("b", sec = 201))) is RatingMatch.Found)
    }

    @Test fun editionsAndCreditsInATitleAreNotVersions() {
        for (title in listOf("Hurt (Remastered 2011)", "Hurt - 2015 Remaster", "Hurt (feat. Somebody)", "Hurt (with Somebody)", "Hurt [Official Video]", "Hurt - Single Version"))
            assertEquals(title, emptySet<String>(), VersionedTitle(title).words)
        assertEquals(setOf("taylor", "s"), VersionedTitle("Fearless (Taylor's Version)").words)
        assertEquals(setOf("live", "reading", "1992"), VersionedTitle("Hurt (Live at Reading 1992)").words)
        assertEquals("led zeppelin iv", VersionedTitle("[Led Zeppelin IV]").key)
        assertEquals(VersionedTitle("Another Brick in the Wall, Part 2").key, VersionedTitle("Another Brick in the Wall, Pt. 2").key)
        assertFalse(VersionedTitle("÷").key == VersionedTitle("+").key)
    }

    @Test fun aSearchByHandPutsTheKnownVersionFirst() {
        assertEquals("1a67e215", sortForSearch("the weeknd blinding lights", answer("blinding-lights")).first().mbid.take(8))
        assertEquals("25d8de5e", sortForSearch("Hurt Johnny Cash", answer("hurt")).first().mbid.take(8))
        assertEquals("f32fab67", sortForSearch("michael jackson thriller", answer("thriller", RatingKind.ALBUM)).first().mbid.take(8))
    }

    @Test fun aSearchByHandPutsTheOneWithEveryWordFirst() {
        val all = listOf(made("right", releases = 3), made("tides", releases = 6, title = "Tides").copy(artist = "Somebody"), made("lights", releases = 25, title = "Lights").copy(artist = "Somebody Else"))
        assertEquals("right", sortForSearch("Harbor Lights - Remastered 2011 The Tides", all).first().mbid)
        assertEquals("right", sortForSearch("Harbor Lights feat. Ann Lee The Tides", all).first().mbid)
        assertEquals("the", sortForSearch("the harbor lights", listOf(made("a").copy(artist = "Somebody"), made("the", title = "The Harbor Lights").copy(artist = "Somebody"))).first().mbid)
    }
}

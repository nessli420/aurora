package com.aurora.music.data

import com.aurora.music.data.remote.RatingLookup
import com.aurora.music.model.Song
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
        // the song came out a year before the album
        assertEquals(2020, target.year)
    }

    @Test fun onlyAnAlbumThatIsListedIsNamedAndWithItsOwnYear() {
        val listed = made("a").copy(year = 1999, releases = listOf(CandidateRelease("Low Water (Deluxe)", setOf("album"), year = 2004), CandidateRelease("Low Water", setOf("album"), year = 2002),
            CandidateRelease("Harbor Lights", setOf("single"), year = 1999), CandidateRelease("Hits", setOf("album", "compilation"))))
        fun shown(album: String) = listed.target(album).let { it.album to it.year }
        assertEquals("Low Water" to 2002, shown("low water"))
        assertEquals("Harbor Lights" to 1999, shown("Harbor Lights"))
        assertEquals("an album without a year has none", "Hits" to 0, shown("Hits"))
        assertEquals("only the file says so", "Low Water" to 2002, shown("Car Mix"))
        assertEquals("" to 1999, listed.copy(releases = emptyList()).target("Car Mix").let { it.album to it.year })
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

    private fun rated(title: String, artist: String) = RatingSubject(RatingKind.ALBUM, title, artist)
    private fun group(id: String, artist: String = "The Tides", count: Int = 1, types: Set<String> = setOf("album"), title: String = "The Tides") =
        RatingCandidate(RatingKind.ALBUM, id, title, artist, types = types, releaseCount = count)

    @Test fun aVersionWithAGuestIsAnotherRecording() {
        val all = answer("versions")
        assertEquals("9ac8eaeb", rankRatings(song("Blinding Lights", "The Weeknd feat. ROSALÍA", "55 Hits été 2021", 203), all).found())
        assertEquals("9ac8eaeb", rankRatings(song("Blinding Lights (feat. ROSALÍA)", "The Weeknd, ROSALÍA", sec = 203), all).found())
        assertEquals("1a67e215", rankRatings(song("Blinding Lights", "The Weeknd", sec = 203), all).found())
        val both = listOf(made("alone", sec = 204, releases = 30), made("guest", sec = 201, releases = 31).copy(artist = "The Tides feat. Ann Lee"))
        for (subject in listOf(song("Harbor Lights (feat. Ann Lee)", "The Tides", "Low Water", 201), song("Harbor Lights", "The Tides & Ann Lee", sec = 203), song("Harbor Lights (with Ann Lee)", "The Tides")))
            assertEquals("guest", (rankRatings(subject, both) as RatingMatch.Found).target.mbid)
        assertEquals("alone", (rankRatings(song("Harbor Lights", "The Tides", sec = 203), both) as RatingMatch.Found).target.mbid)
    }

    @Test fun aGuestTheTagsLeaveOutOnlyMattersWhenBothVersionsExist() {
        val guest = made("guest", releases = 60).copy(artist = "The Tides feat. Ann Lee")
        assertTrue(rankRatings(song("Harbor Lights", "The Tides", sec = 200), listOf(guest)) is RatingMatch.Found)
        val alone = made("alone", album = "Essentials")
        assertEquals("guest", (rankRatings(song("Harbor Lights", "The Tides", "Low Water", 200), listOf(guest, alone)) as RatingMatch.Found).target.mbid)
        assertEquals(2, rankRatings(song("Harbor Lights", "The Tides", sec = 200), listOf(guest, alone)).options().size)
        // with two guests to choose from, neither is a copy of the other
        assertEquals(2, rankRatings(song("Harbor Lights", "The Tides", sec = 200), listOf(guest, guest.copy(mbid = "other", artist = "The Tides feat. Bob Ray"))).options().size)
    }

    @Test fun sharingOnlyTheComposerIsNotEnough() {
        val other = made("other").copy(artist = "Ludwig van Beethoven")
        val asked = song("Harbor Lights", "Ludwig van Beethoven, Berliner Philharmoniker, Herbert von Karajan", "Symphonies", 200)
        assertEquals(listOf("other"), rankRatings(asked, listOf(other)).options().map { it.mbid })
        assertTrue(rankRatings(asked.copy(album = "Low Water"), listOf(other)) is RatingMatch.Found)
        assertTrue(narrowQuery(asked).contains("""(artist:"Ludwig van Beethoven" OR artist:"Berliner Philharmoniker" OR artist:"Herbert von Karajan")"""))
    }

    @Test fun wordsInTheNamesOfCompilationsDoNotMakeItThatVersion() {
        val all = answer("versions")
        for (subject in listOf(song("Love Story (Pop Mix)", "Taylor Swift"), song("Love Story (Pop Mix)", "Taylor Swift", sec = 234), song("Love Story (Pop Mix)", "Taylor Swift", "Fearless", 234)))
            assertEquals("a3f8aea5", rankRatings(subject, all).found())
        val hits = made("a").copy(releases = listOf("Pop Party", "The Best Mix", "Club Karaoke").map { CandidateRelease(it) })
        for (version in listOf("Pop Mix", "Club Mix", "Karaoke Version")) assertTrue(version, rankRatings(song("Harbor Lights ($version)", "The Tides"), listOf(hits)) is RatingMatch.Unclear)
        // the place of a live version is often only in the name of the record
        val stage = made("stage", "live", types = setOf("album", "live"), album = "Live at Reading")
        assertTrue(rankRatings(song("Harbor Lights (Live at Reading)", "The Tides"), listOf(stage)) is RatingMatch.Found)
    }

    @Test fun oneReleaseWithAnotherTrackTitleDoesNotRenameTheSong() {
        val all = listOf(made("album", sec = 320, releases = 80).copy(names = listOf("Harbor Lights", "Harbor Lights (radio edit)")), made("edit", "short radio edit", sec = 235, releases = 10))
        assertEquals("edit", (rankRatings(song("Harbor Lights (Radio Edit)", "The Tides"), all) as RatingMatch.Found).target.mbid)
    }

    @Test fun theAlbumCanSayWhichVersionItIs() {
        val all = answer("versions")
        assertEquals("3d33d5e4", rankRatings(song("Bohemian Rhapsody", "Queen", "Greatest Karaoke Hits", 358), all).found())
        assertEquals("93484aa2", rankRatings(song("Love Story", "Taylor Swift", "Fearless (Taylor's Version)", 235), all).found())
        for (album in listOf("Greatest Hits (Live)", "Greatest Hits Live")) assertEquals(album, "1ff1c3ae", rankRatings(song("Don't Stop Believin'", "Journey", album, 250), all).found())
        for (album in listOf("MTV Unplugged in New York (Live)", "MTV Unplugged in New York")) assertEquals(album, "d550b70a", rankRatings(song("About a Girl", "Nirvana", album, 217), answer("about-a-girl")).found())
        assertTrue(narrowQuery(song("About a Girl", "Nirvana", "MTV Unplugged in New York (Live)", 217)).contains("comment:live OR secondarytype:live"))
        val studio = made("studio", releases = 90)
        val acoustic = made("acoustic", "acoustic", sec = 204, releases = 6, album = "Low Water Acoustic")
        assertEquals("acoustic", (rankRatings(song("Harbor Lights", "The Tides", "Low Water Acoustic", 204), listOf(studio, acoustic)) as RatingMatch.Found).target.mbid)
        // when that version isn't listed, the usual one is only a guess
        for (album in listOf("Low Water Acoustic", "Low Water (Live)", "Low Water (Ann's Version)", "Live at Reading"))
            assertTrue(album, rankRatings(song("Harbor Lights", "The Tides", album, 200), listOf(studio)) is RatingMatch.Unclear)
        for (album in listOf("Low Water (Deluxe Version)", "Low Water (Japan Edition)", "Where We Live Now")) assertTrue(album, rankRatings(song("Harbor Lights", "The Tides", album, 200), listOf(studio)) is RatingMatch.Found)
    }

    @Test fun theOneOnTheNamedAlbumComesFirst() {
        val known = made("known", releases = 70, album = "First")
        assertEquals("named", (rankRatings(song("Harbor Lights", "The Tides", "Second", 202), listOf(known, made("named", sec = 202, album = "Second"))) as RatingMatch.Found).target.mbid)
        // something keeps that one from being sure, but it still raises the question
        assertEquals(2, rankRatings(song("Harbor Lights", "The Tides", "Second", 202), listOf(known, made("named", "demo", 202, album = "Second"))).options().size)
    }

    @Test fun aSingleOrEpIsNotTheAlbumOfThatName() {
        val all = answer("thriller", RatingKind.ALBUM)
        for (title in listOf("Thriller (Single)", "Thriller [Single]", "Thriller - Single")) assertEquals(title, "3a7817b5", rankRatings(rated(title, "Michael Jackson"), all).found())
        assertTrue(rankRatings(rated("Thriller - EP", "Michael Jackson"), all) is RatingMatch.Unclear)
        val both = listOf(group("lp", count = 12), group("ep", count = 3, types = setOf("ep")))
        assertEquals("ep", (rankRatings(rated("The Tides (EP)", "The Tides"), both) as RatingMatch.Found).target.mbid)
        assertEquals("lp", (rankRatings(rated("The Tides", "The Tides"), both) as RatingMatch.Found).target.mbid)
    }

    @Test fun twoAlbumsOfOneNameAreAskedAbout() {
        val all = answer("weezer", RatingKind.ALBUM)
        val two = all.filter { it.note == "Blue Album" || it.note == "White Album" }
        assertEquals(setOf("Blue Album", "White Album"), rankRatings(rated("Weezer", "Weezer"), two).options().map { it.note }.toSet())
        assertEquals("18fa1fe1", rankRatings(rated("Weezer (White Album)", "Weezer"), all).found())
        // a bootleg or a live record of that name is no second album
        val others = listOf(group("album", count = 18), group("live", count = 5, types = setOf("album", "live")), group("bootleg").copy(releases = listOf(CandidateRelease("The Tides", official = false))))
        assertEquals("album", (rankRatings(rated("The Tides", "The Tides"), others) as RatingMatch.Found).target.mbid)
    }

    @Test fun theSingleOfASoundtracksTitleSongIsNotTheSoundtrack() {
        val single = group("single", "Ray Parker, Jr.", 20, setOf("single"), "Ghostbusters")
        val soundtrack = group("soundtrack", "Various Artists", 25, setOf("album", "soundtrack"), "Ghostbusters")
        assertEquals(setOf("single", "soundtrack"), rankRatings(rated("Ghostbusters", "Ray Parker, Jr."), listOf(single, soundtrack)).options().map { it.mbid }.toSet())
        assertEquals("single", (rankRatings(rated("Ghostbusters - Single", "Ray Parker, Jr."), listOf(single, soundtrack)) as RatingMatch.Found).target.mbid)
        // the artist's own album of that name is still the likely one
        assertEquals("own", (rankRatings(rated("Ghostbusters", "Ray Parker, Jr."), listOf(soundtrack, single.copy(mbid = "own", types = setOf("album")))) as RatingMatch.Found).target.mbid)
        assertEquals("""(releasegroup:"Ghostbusters" OR release:"Ghostbusters") AND (artist:"Ray Parker" OR artist:"Jr." OR artist:"Various Artists")""", narrowQuery(rated("Ghostbusters", "Ray Parker, Jr.")))
    }

    @Test fun aSongDoesNotTellWhichOfTwoAlbumsItIsOn() {
        val own = group("own", "Ray Parker, Jr.", title = "Ghostbusters")
        val soundtrack = group("soundtrack", "Various Artists", 25, setOf("album", "soundtrack"), "Ghostbusters")
        val page = rated("Ghostbusters", "Ray Parker, Jr.")
        val ofSong = Song("1", "Ghostbusters", "Ray Parker, Jr.", "Ghostbusters", "", 240).albumSubject()!!
        assertEquals("own", (rankRatings(page, listOf(soundtrack, own)) as RatingMatch.Found).target.mbid)
        assertEquals(listOf("own", "soundtrack"), rankRatings(ofSong, listOf(soundtrack, own)).options().map { it.mbid })
        assertEquals(setOf("own", "soundtrack"), rankRatings(ofSong, listOf(soundtrack.copy(types = setOf("album", "live")), own)).options().map { it.mbid }.toSet())
        // with one of them there is nothing to ask, and a single, a bootleg or another album is none
        for (rest in listOf(emptyList(), listOf(soundtrack.copy(types = setOf("single"))), listOf(soundtrack.copy(title = "Ghostbusters (Karaoke)")),
            listOf(soundtrack.copy(releases = listOf(CandidateRelease("Ghostbusters", official = false))))))
            assertEquals("$rest", "own", (rankRatings(ofSong, rest + own) as RatingMatch.Found).target.mbid)
        assertEquals("soundtrack", (rankRatings(ofSong.copy(artist = "Various Artists"), listOf(soundtrack, own)) as RatingMatch.Found).target.mbid)
    }

    @Test fun marksThatMakeAnotherWordAreKept() {
        for ((asked, other) in listOf("バード" to "ハート", "パパ" to "ハハ", "ガール" to "カール", "तेरा" to "तेरी", "เสื้อ" to "เสือ")) {
            val all = listOf(made("other", releases = 10, title = other), made("asked", sec = 180, title = asked))
            assertEquals(asked, "asked", (rankRatings(song(asked, "The Tides"), all) as RatingMatch.Found).target.mbid)
        }
        for ((one, same) in listOf("Déjà Vu" to "Deja Vu", "Ελλάδα" to "Ελλαδα", "Чёрный" to "Черный", "Café バード" to "Cafe バード")) assertEquals(VersionedTitle(one).key, VersionedTitle(same).key)
    }

    @Test fun aSingleVersionIsNotTheAlbumVersion() {
        val all = listOf(made("album", "album version", 141, 80), made("single", "single version", 142, 20, album = "Past Masters"))
        assertEquals("single", (rankRatings(song("Harbor Lights (Original Single Version)", "The Tides", "Past Masters (Vols. 1 & 2 / Remastered)", 142), all) as RatingMatch.Found).target.mbid)
        assertEquals("album", (rankRatings(song("Harbor Lights - Album Version", "The Tides", sec = 142), all) as RatingMatch.Found).target.mbid)
        assertTrue(rankRatings(song("Harbor Lights (Single Version)", "The Tides"), listOf(made("both", "album / single version"))) is RatingMatch.Found)
    }

    @Test fun aSearchByHandPutsTheOneWithEveryWordFirst() {
        val all = listOf(made("right", releases = 3), made("tides", releases = 6, title = "Tides").copy(artist = "Somebody"), made("lights", releases = 25, title = "Lights").copy(artist = "Somebody Else"))
        assertEquals("right", sortForSearch("Harbor Lights - Remastered 2011 The Tides", all).first().mbid)
        assertEquals("right", sortForSearch("Harbor Lights feat. Ann Lee The Tides", all).first().mbid)
        assertEquals("the", sortForSearch("the harbor lights", listOf(made("a").copy(artist = "Somebody"), made("the", title = "The Harbor Lights").copy(artist = "Somebody"))).first().mbid)
    }
}

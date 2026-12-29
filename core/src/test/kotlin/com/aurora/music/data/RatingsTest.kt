package com.aurora.music.data

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RatingsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file get() = File(tmp.root, "ratings.json")
    private fun target(mbid: String) = RatingTarget(RatingKind.SONG, mbid, "Title $mbid", "Artist", "Album", 1999, 215, "live")
    private fun ratings(name: String) = Ratings(tmp.newFolder(name))
    private fun seen(title: String) = Seen(RatingSubject(RatingKind.SONG, title, "Artist"))
    private fun Ratings.setMatch(title: String, target: RatingTarget) = setMatch(seen(title), target)
    private fun Ratings.match(title: String) = known(seen(title))?.target
    // as they are saved for songs that only have a title
    private fun matched(vararg targets: Pair<String, RatingTarget>) = targets.fold(emptyMap<String, List<Matched>>()) { all, (title, target) -> all.with(seen(title), target, picked = false, offered = false) }
    private fun reopened() = Ratings(tmp.root).saved.value

    @Test fun everythingSurvivesARestart() {
        val ratings = Ratings(tmp.root)
        ratings.setMatch("song|a", target("1"))
        ratings.setMatch(Seen(RatingSubject(RatingKind.ALBUM, "b", "Artist", mbid = "2", itemId = "7"), "server"), RatingTarget(RatingKind.ALBUM, "2", "Album", "Artist", releases = setOf("3")), picked = true)
        ratings.setStars("1", 4)
        ratings.setFeeling("1", -1)
        ratings.setCommunity("2", CommunityRating(4.35f, 12))
        ratings.setStarsBefore("1", Before(RatingKind.ALBUM, null, 5, slip = true)); ratings.setFeelingBefore("1", Before(RatingKind.SONG, 1, null, moved = true))
        assertTrue(ratings.flushNow())
        assertEquals(target("1"), Ratings(tmp.root).match("song|a"))
        assertEquals(ratings.saved.value, reopened())
        assertEquals(mapOf("2" to CommunityRating(4.35f, 12)), reopened().community)
    }

    @Test fun onlyARatingThatWasTakenBackIsRemembered() {
        val ratings = Ratings(tmp.root)
        ratings.setCommunity("1", CommunityRating(3f, 1)); ratings.setCommunity("1", null)
        ratings.setStars("1", 0); ratings.setFeeling("1", 0)
        assertEquals(Ratings.Saved(), ratings.saved.value)
        assertNull(ratings.exportBackup(null))

        ratings.setStars("1", 4); ratings.setStars("1", 0)
        ratings.setFeeling("1", 1); ratings.setFeeling("1", 0)
        assertTrue(ratings.flushNow())
        assertEquals(Ratings.Saved(stars = mapOf("1" to 0), feelings = mapOf("1" to 0)), reopened())
    }

    @Test fun aNewIdTakesOverWhatTheOldOneHad() {
        val ratings = Ratings(tmp.root)
        ratings.setMatch("a", target("1")); ratings.setMatch("b", target("2")); ratings.setMatch("c", target("1"))
        ratings.setStars("1", 4); ratings.setStars("2", 3); ratings.setFeeling("1", 1)
        ratings.setCommunity("1", CommunityRating(3f, 1))
        ratings.move("1", "3")
        val moved = target("1").copy(mbid = "3")
        assertEquals(Ratings.Saved(matched("a" to moved, "b" to target("2"), "c" to moved), mapOf("2" to 3, "3" to 4), mapOf("3" to 1)), ratings.saved.value)
        // what the other one has counts, unless it was only taken back
        ratings.move("2", "3")
        assertEquals(mapOf("3" to 4), ratings.saved.value.stars)
        ratings.setFeeling("4", 1); ratings.setFeeling("4", 0)
        ratings.move("3", "4")
        assertTrue(ratings.flushNow())
        assertEquals(mapOf("4" to 1), reopened().feelings)
        assertEquals(setOf("4"), reopened().matched.values.flatten().map { it.target.mbid }.toSet())
    }

    @Test fun disconnectingForgetsOnlyWhatBelongsToThatLogin() {
        val ratings = Ratings(tmp.root)
        ratings.setMatch("song|a", target("1"))
        ratings.setStars("1", 4)
        ratings.setFeeling("1", 1)
        ratings.setStarsBefore("1", Before(RatingKind.SONG, 2, 3)); ratings.setFeelingBefore("1", Before(RatingKind.SONG, 0, -1))
        assertFalse("only an open sheet needs these", "Before" in ratings.exportBackup(null)!!.replace("\"starsBefore\":{}", "").replace("\"feelingsBefore\":{}", ""))
        ratings.setFeelingBefore("1", null)
        ratings.forgetStars()
        assertEquals(Ratings.Saved(matched("song|a" to target("1")), feelings = mapOf("1" to 1)), ratings.saved.value)
        ratings.forgetFeelings()
        assertTrue(ratings.flushNow())
        assertEquals(Ratings.Saved(matched("song|a" to target("1"))), reopened())
    }

    @Test fun aBackupBringsMatchesAndOwnRatingsAndCanBeUndone() {
        val old = ratings("old")
        old.setMatch("both", target("1")); old.setMatch("old", target("2"))
        old.setStars("1", 5); old.setStars("2", 3)
        old.setFeeling("1", 1)
        old.setCommunity("1", CommunityRating(2f, 9))
        val backup = old.exportBackup(null)!!
        assertFalse("votes" in backup)

        val here = Ratings(tmp.root)
        here.setMatch("both", target("9")); here.setMatch("here", target("3"))
        here.setStars("1", 1); here.setStars("3", 2)
        here.setFeeling("3", -1)
        here.setCommunity("3", CommunityRating(4f, 7))
        val before = here.saved.value
        val undo = here.restoreBackup(backup)
        val restored = Ratings.Saved(
            matched("both" to target("1"), "here" to target("3"), "old" to target("2")),
            mapOf("1" to 1, "3" to 2, "2" to 3), mapOf("3" to -1, "1" to 1), mapOf("3" to CommunityRating(4f, 7)),
        )
        assertEquals(restored, here.saved.value)
        assertEquals(restored, reopened())

        // the average of a song looked at since then is no reason to keep the backup
        here.setCommunity("1", CommunityRating(3f, 4))
        assertTrue(undo())
        assertEquals(before.copy(community = before.community + ("1" to CommunityRating(3f, 4))), here.saved.value)
        assertEquals(here.saved.value, reopened())
    }

    @Test fun anOlderBackupLeavesWhatWasRatedSinceAlone() {
        val here = Ratings(tmp.root)
        here.setMatch("song", target("wrong")); here.setMatch("album", target("2"))
        here.setStars("1", 2); here.setStars("2", 3)
        here.setFeeling("1", 1); here.setFeeling("2", -1)
        val backup = here.exportBackup(null)!!
        here.setMatch("song", target("right"))
        here.setStars("right", 5); here.setStars("1", 5); here.setStars("2", 0)
        here.setFeeling("1", -1); here.setFeeling("2", 0)
        val before = here.saved.value
        here.restoreBackup(backup)
        assertEquals(before, here.saved.value)
        assertEquals(before, reopened())

        // the last one that was taken back stays away too
        val single = ratings("single")
        single.setStars("1", 2)
        val older = single.exportBackup(null)!!
        single.setStars("1", 0)
        single.restoreBackup(older)
        assertEquals(mapOf("1" to 0), single.saved.value.stars)
    }

    @Test fun aBackupOfSomebodyElseBringsOnlyTheirMatches() {
        val anna = ratings("anna")
        anna.starsBelongTo("anna"); anna.feelingsBelongTo("anna_lb")
        anna.setMatch("x", target("x")); anna.setMatch("y", target("y"))
        anna.setStars("x", 1); anna.setStars("y", 1)
        anna.setFeeling("x", -1)
        val backup = anna.exportBackup(null)!!

        val ben = ratings("ben")
        ben.starsBelongTo("ben"); ben.feelingsBelongTo("ben")
        ben.setStars("x", 5)
        ben.restoreBackup(backup)
        assertEquals(Ratings.Saved(anna.saved.value.matched, mapOf("x" to 5), musicBrainz = "ben", listenBrainz = "ben"), ben.saved.value)

        // her own new phone, with another spelling of one name and somebody else on the other service
        val phone = ratings("phone")
        phone.starsBelongTo("Anna"); phone.feelingsBelongTo("ben")
        phone.restoreBackup(backup)
        assertEquals(anna.saved.value.stars, phone.saved.value.stars)
        assertEquals(emptyMap<String, Int>(), phone.saved.value.feelings)
    }

    @Test fun aBackupFromBeforeTheSignInWaitsForItsOwner() {
        val anna = ratings("anna")
        anna.starsBelongTo("anna"); anna.feelingsBelongTo("anna")
        anna.setMatch("x", target("x")); anna.setStars("x", 1); anna.setFeeling("x", -1)
        val backup = anna.exportBackup(null)!!
        for (name in listOf("anna", "ben")) {
            val dir = tmp.newFolder("for $name")
            Ratings(dir).restoreBackup(backup)
            val here = Ratings(dir)
            assertEquals(anna.saved.value, here.saved.value)
            here.starsBelongTo(name); here.feelingsBelongTo(name)
            assertTrue(here.flushNow())
            val kept = if (name == "anna") anna.saved.value else Ratings.Saved(anna.saved.value.matched, musicBrainz = "ben", listenBrainz = "ben")
            assertEquals(kept, Ratings(dir).saved.value)
            // the next one to sign in is asked for again
            here.forgetStars(); here.forgetFeelings()
            assertEquals(Ratings.Saved(anna.saved.value.matched), here.saved.value)
        }

        // rated here before the name was known, so it can't be told whose the backup is
        val nameless = ratings("nameless")
        nameless.setStars("y", 3)
        nameless.restoreBackup(backup)
        nameless.starsBelongTo("ben")
        assertEquals(mapOf("y" to 3), nameless.saved.value.stars)
    }

    @Test fun aNameAloneIsNothingToBackUp() {
        val ratings = Ratings(tmp.root)
        ratings.starsBelongTo("anna"); ratings.feelingsBelongTo("anna")
        assertNull(ratings.exportBackup(null))
    }

    @Test fun aNewerRatingIsNotUndoneWithTheBackup() {
        val here = Ratings(tmp.root)
        val undo = here.restoreBackup("""{"stars":{"1":5}}""")
        here.setStars("1", 2)
        assertFalse(undo())
        assertEquals(mapOf("1" to 2), here.saved.value.stars)
    }

    @Test fun aBackupThatCannotBeReadOrSavedChangesNothing() {
        var full = false
        val here = Ratings(tmp.root) { file, bytes -> if (full) throw IOException("disk full") else persistBackupFileAtomically(file, bytes) }
        here.setStars("1", 4)
        assertTrue(here.flushNow())
        for (broken in listOf("not json", "null", "[]", """{"stars":{"1":"five"}}""")) assertThrows(broken, Exception::class.java) { here.restoreBackup(broken) }
        full = true
        assertThrows(IOException::class.java) { here.restoreBackup("""{"stars":{"1":5}}""") }
        assertEquals(Ratings.Saved(stars = mapOf("1" to 4)), here.saved.value)
        assertEquals(here.saved.value, reopened())
    }

    @Test fun anUnreadableFileIsPutAside() {
        file.writeText("""{"stars":{"1":""")
        val ratings = Ratings(tmp.root)
        assertEquals(Ratings.Saved(), ratings.saved.value)
        ratings.setStars("2", 3)
        assertTrue(ratings.flushNow())
        assertEquals("""{"stars":{"1":""", unreadableCopies(file).single().readText())
        assertEquals(mapOf("2" to 3), reopened().stars)
    }

    @Test fun signingOutLeavesNoUnreadableCopyBehind() {
        for (forget in listOf(Ratings::forgetStars, Ratings::forgetFeelings)) {
            file.writeText("""{"stars":{"1":""")
            val ratings = Ratings(tmp.root)
            assertEquals(1, unreadableCopies(file).size)
            forget(ratings)
            assertEquals(emptyList<File>(), unreadableCopies(file))
        }
    }

    @Test fun namesThatDifferByADotlessLetterAreTwoPeople() {
        val theirs = ratings("theirs").apply { starsBelongTo("yildiz"); setStars("1", 4) }
        val mine = ratings("mine").apply { starsBelongTo("y\u0131ld\u0131z") }
        mine.restoreBackup(theirs.exportBackup(null)!!)
        assertEquals(emptyMap<String, Int>(), mine.saved.value.stars)
        theirs.starsBelongTo("y\u0131ld\u0131z")
        assertEquals(emptyMap<String, Int>(), theirs.saved.value.stars)
    }

    @Test fun entriesThatMakeNoSenseAreLeftOut() {
        file.writeText(
            """{"matched":{"a":[{"target":{"kind":"SONG","mbid":"1"}},{"target":{"kind":"PLANET","mbid":"2"}},null,{}],"b":[{"target":{"kind":"SONG"}}],"c":[null],"d":null},
            "stars":{"1":4,"2":0,"3":900,"4":null,"5":-1},"feelings":{"1":-1,"2":7},"community":{"1":null}}""",
        )
        assertEquals(Ratings.Saved(mapOf("a" to listOf(Matched(RatingTarget(RatingKind.SONG, "1", "", "")))), mapOf("1" to 4, "2" to 0), mapOf("1" to -1)), reopened())
    }

    @Test fun theOldestMatchesAndAveragesMakeRoomButNothingOfTheListenersOwn() {
        val most = 2000
        fun many(prefix: String, count: Int, mbid: (Int) -> String) = (1..count).associate { i -> matched("$prefix$i" to target(mbid(i))).entries.single().toPair() }
        val full = Ratings.Saved(
            matched = many("key", most + 2) { "$it" },
            stars = (1..3 * most).associate { "s$it" to 5 } + ("1" to 4),
            feelings = mapOf("2" to -1),
            community = (1..most).associate { "$it" to CommunityRating(3f, it) },
        )
        file.writeText(Gson().toJson(full))
        val ratings = Ratings(tmp.root)
        assertEquals(full, ratings.saved.value)

        ratings.setMatch("new", target("new"))
        ratings.setCommunity("new", CommunityRating(4f, 1))
        val now = ratings.saved.value
        // the first two are rated, so the third is the oldest that can go
        assertEquals(full.matched - matched("key3" to target("3")).keys + matched("new" to target("new")), now.matched)
        assertEquals(full.community - "1" + ("new" to CommunityRating(4f, 1)), now.community)
        assertEquals(full.stars, now.stars)
        assertEquals(full.feelings, now.feelings)

        // a backup can't make it grow either
        ratings.restoreBackup(Gson().toJson(Ratings.Saved(matched = many("more", most) { "m$it" })))
        assertEquals(most + 2, ratings.saved.value.matched.size)
        assertEquals(target("1"), ratings.match("key1"))
        assertEquals(target("m$most"), ratings.match("more$most"))
        assertEquals(full.stars, ratings.saved.value.stars)
    }
}

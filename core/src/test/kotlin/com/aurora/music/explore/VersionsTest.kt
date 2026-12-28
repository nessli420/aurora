package com.aurora.music.explore

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionsTest {
    private fun song(title: String, artist: String, album: String = "", seconds: Int = 0) = Song("id", title, artist, album, "", seconds)

    @Test fun anotherTakeSaysSo() {
        listOf("mitski - wife (cover)", "Feel It (Live in Houston)", "Riptide\u00a0- Live at Sydney Opera House", "Drift Away - Omnichord cover", "Washing Machine Heart - Piano Version",
            "End of Beginning (Gravagerz REMIX)", "Class of 2013 (Audiotree Live Version)", "505, slowed - Arctic Monkeys", "Somewhere Only We Know (BBC Steve Lamacq Session / 2003)",
            "The American Dawn - Her (Astro Swae Edit) [HZRX]", "Rosyln (Made Famous By Bon Iver & St. Vincent)", "On The Rocks (Acoustic)", "Headlock (Instrumental)", "my musics violent cover",
            "Steve Lacy - Bad Habit 432hz", "ベテルギウス 歌ってみた", "\uD835\uDE7D\uD835\uDE98\uD835\uDE8B\uD835\uDE98\uD835\uDE8D\uD835\uDEA2 \uD835\uDE9C\uD835\uDE95\uD835\uDE98\uD835\uDEA0\uD835\uDE8E\uD835\uDE8D")
            .forEach { assertTrue(it, Versions.isMarked(song(it, "Somebody"))) }
        assertTrue(Versions.isMarked(song("Fake Plastic Trees", "Radiohead", "Live at Earls Court")))
        assertTrue(Versions.isMarked(song("Creep", "Radiohead", "A Tribute to Radiohead")))
        assertTrue(Versions.isMarked(song("Creep", "Karaoke Diamonds", "Creep")))
    }

    @Test fun theSongItselfIsLeftAlone() {
        listOf("Live Forever", "Live and Let Die", "Another Drink (1993 Remaster)", "Alright (Studio version)", "Dreams - Radio Edit", "This Charming Man (Single Version) [2008 Remaster]", "Undercover Lover",
            "Discover", "Tom's Diner (7\" Version)", "I'll Be (45 Version)", "Sway (Radio Version)", "Green Eyes (Want It All)", "Humane & Live", "Home (feat. Somebody)", "Recover", "Olive", "Creditor")
            .forEach { assertFalse(it, Versions.isMarked(song(it, "Somebody", "Somewhere"))) }
        assertFalse(Versions.isMarked(song("Violet", "Hole", "Live Through This")))
        assertFalse(Versions.isMarked(song("Sunday", "The Cranberries", "Everybody Else Is Doing It, So Why Can't We? (The Complete Sessions 1991-1993)")))
    }

    @Test fun anUploadOfSomebodyElsesSongIsACopy() {
        listOf("Radiohead - Creep" to "deathismercy", "Door - Mitski" to "unsavedinfo", "Suki Waterhouse || Good Looking" to "alicia c.", "Surf Curse ~ Freaks" to "———", "Pixies - Where is my mind?" to "skylineguy")
            .forEach { (title, by) -> assertTrue(title, Versions.isCopy(song(title, by))) }
        listOf("alex g archive & Knalerwten", "alex_g_online", "Alex G Offline").forEach { assertTrue(it, Versions.isCopy(song("Hit", it, "Hit"))) }
        assertFalse("a band of that name", Versions.isCopy(song("Again", "Archive", "You All Look the Same to Me")))
        listOf("Cavetown - Devil Town" to "Cavetown", "strangers - proderics" to "proderics, melodybloom", "David Bowie - Starman" to "DavidBowieOfficial", "Her - The American Dawn (official)" to "The American Dawn", "Spider-Man" to "Somebody")
            .forEach { (title, by) -> assertFalse(title, Versions.isCopy(song(title, by))) }
        assertFalse("an album has its own way with titles", Versions.isCopy(song("Love Theme - From the Film", "Somebody", "The Film")))
    }

    @Test fun versionsAreKnownByTheirNames() {
        val creep = song("Creep", "Radiohead", "Pablo Honey", 238)
        assertTrue(Versions.isSame(song("Creep", "Somebody"), creep))
        assertTrue(Versions.isSame(song("Creep", "Somebody"), song("Radiohead - Creep (Lyrics)", "uploads")))
        assertTrue(Versions.isSame(song("Boys Dont Cry", "x"), song("Boys Don\u2019t Cry - 2006 Remaster", "The Cure")))
        assertFalse(Versions.isSame(song("The Nerdy Girl No One Noticed Became", "Keith Reid"), song("No One Noticed", "The Marías")))
        assertTrue("the artist is in the title", Versions.names(song("Tired Beabadoobee", "Aiden Yoo"), song("Tired", "beabadoobee")))
        assertTrue(Versions.names(song("No Surprises (Radiohead)", "Saint Nothing"), song("No Surprises", "Radiohead")))
        assertFalse(Versions.names(song("Creep", "Radiohead"), creep))
    }

    @Test fun aShortTitleNeedsMoreThanItself() {
        val strangers = song("Strangers", "The Kinks", seconds = 200)
        assertFalse(Versions.isSure(song("Strangers", "Small Band", seconds = 135), strangers, byTitle = true))
        assertTrue("just as long", Versions.isSure(song("Strangers", "uploads", seconds = 201), strangers, byTitle = false))
        assertTrue("theirs", Versions.isSure(song("Strangers", "The Kinks", seconds = 90), strangers, byTitle = false))
        assertTrue("nobody else thinks of that", Versions.isSure(song("Where'd All the Time Go", "TTW"), song("Where'd All the Time Go", "Dr. Dog"), byTitle = true))
        assertFalse("many do of others", Versions.isSure(song("There Must Be a Way", "Bedroom"), song("There Must Be a Way", "Crooner"), byTitle = false))
        assertTrue(Versions.isCopy(song("Under My Thumb", "The Rolling Stones - Topic")))
        assertTrue(Versions.isSure(song("Winter Wonderland", "Remi Wolf"), song("Winter Wonderland", "Laufey"), byTitle = true))
        assertFalse(Versions.isSure(song("Remember Me", "Contact High Music"), song("Remember Me", "Lucky Dube"), byTitle = true))
        assertEquals("nobody", Versions.tune("Nobody [Official Video]"))
    }
}

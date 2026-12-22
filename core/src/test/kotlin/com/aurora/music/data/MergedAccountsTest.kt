package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MergedAccountsTest {
    private fun spotify(name: String) = Session("https://open.spotify.com", name, "", "token-$name", ServerType.SPOTIFY, name)
    private val anna = spotify("anna")
    private val ben = spotify("ben")
    private val server = Session("http://nas:4533", "anna", "salt", "token")
    private val all = listOf(anna, ben, server)
    private fun keys(vararg sessions: Session) = sessions.mapTo(HashSet()) { it.accountKey() }

    @Test fun onlyOneSpotifyAccountTakesPartAndTheActiveOneComesFirst() {
        assertEquals(listOf(anna, server), mergedAccounts(all, emptySet(), server))
        assertEquals(listOf(ben, server), mergedAccounts(all, emptySet(), ben))
        assertEquals(listOf(ben), mergedAccounts(all, keys(ben), anna))
        assertEquals(emptyList<Session>(), mergedAccounts(all, setOf(MERGE_NONE), anna))
    }

    @Test fun switchingTheSecondSpotifyAccountOnTakesThePlaceOfTheFirst() {
        val swapped = mergeKeysAfter(ben, all, emptySet(), active = anna)
        assertEquals(listOf(ben, server), mergedAccounts(all, swapped, anna))
        assertEquals(listOf(anna, server), mergedAccounts(all, mergeKeysAfter(anna, all, swapped, anna), anna))
    }

    @Test fun switchingASpotifyAccountOffLetsNoOtherSlipIn() {
        val off = mergeKeysAfter(anna, all, emptySet(), active = anna)
        assertEquals(listOf(server), mergedAccounts(all, off, anna))
        assertEquals(setOf(MERGE_NONE), mergeKeysAfter(server, all, off, anna))
    }

    @Test fun anotherSwitchLeavesTheSpotifyAccountsAlone() {
        val next = mergeKeysAfter(server, all, emptySet(), active = anna)
        assertEquals(listOf(anna), mergedAccounts(all, next, anna))
        // the other one still takes over once it is the active account
        assertEquals(listOf(ben), mergedAccounts(all, next, ben))
    }

    @Test fun anAccountThatIsSignedOutKeepsItsPlace() {
        val away = Session("http://office", "anna", "salt", "token")
        assertEquals(keys(away), mergeKeysAfter(server, listOf(server), keys(server, away), server))
    }

    @Test fun accountsOfOneServiceAreToldApartByTheirUser() {
        assertEquals(listOf("anna · open.spotify.com", "ben · open.spotify.com", "nas:4533"), accountDetails(all))
    }
}

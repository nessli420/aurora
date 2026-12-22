package com.aurora.music.data

/** The accounts of [servers] the merged library is made of. Spotify accounts share one web player page, so only one takes part, [active] first. */
fun mergedAccounts(servers: List<Session>, mergeKeys: Set<String>, active: Session?): List<Session> {
    // empty = all servers MERGE_NONE sentinel = local files only
    if (mergeKeys == setOf(MERGE_NONE)) return emptyList()
    val picked = servers.filter { mergeKeys.isEmpty() || it.accountKey() in mergeKeys }
    val spotify = picked.filter { it.type == ServerType.SPOTIFY }
    val kept = spotify.firstOrNull { it.accountKey() == active?.accountKey() } ?: spotify.firstOrNull()
    return picked.filter { it.type != ServerType.SPOTIFY || it == kept }
}

/** The merge setting after the switch of [tapped] was used. */
fun mergeKeysAfter(tapped: Session, servers: List<Session>, mergeKeys: Set<String>, active: Session?): Set<String> {
    val current = when {
        mergeKeys == setOf(MERGE_NONE) -> emptySet()
        mergeKeys.isEmpty() -> servers.mapTo(LinkedHashSet()) { it.accountKey() }
        else -> mergeKeys
    }
    val key = tapped.accountKey()
    // no other spotify account may slip in for the one switched off, or stay beside the one switched on
    val rest = current - key - servers.filter { it.type == ServerType.SPOTIFY && tapped.type == ServerType.SPOTIFY }.mapTo(HashSet()) { it.accountKey() }
    val next = if (mergedAccounts(servers, mergeKeys, active).any { it.accountKey() == key }) rest else rest + key
    return next.ifEmpty { setOf(MERGE_NONE) }
}

/** The line under each account's service: its address, and whose account it is when the service is there twice. */
fun accountDetails(servers: List<Session>): List<String> {
    val types = servers.groupingBy { it.type }.eachCount()
    return servers.map { s ->
        val address = s.server.removePrefix("http://").removePrefix("https://")
        if (types.getValue(s.type) > 1) "${s.username} · $address" else address
    }
}

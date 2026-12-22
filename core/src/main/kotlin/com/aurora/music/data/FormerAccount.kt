package com.aurora.music.data

// what the account that saved a download is to the one that asks for the song now
enum class FormerAccount {
    // not saved in aurora any more
    GONE,
    // at another address or, on plex, with a new token
    SAME_LOGIN,
    ANOTHER,
}

fun formerAccount(saved: List<Session>, former: String?, current: String?): FormerAccount {
    fun session(provider: String?) = saved.firstOrNull { PlaybackSourceIdentity.fromSession(it, "").providerId == provider }
    // an empty list only means that the accounts aren't loaded yet
    val now = session(current) ?: return FormerAccount.ANOTHER
    if (former?.startsWith("provider:") != true) return FormerAccount.ANOTHER
    val before = session(former) ?: return FormerAccount.GONE
    val sameUser = before.type == now.type && before.userId == now.userId &&
        // plex files the server's name there
        (now.type == ServerType.PLEX || before.username.equals(now.username, ignoreCase = true))
    return if (sameUser) FormerAccount.SAME_LOGIN else FormerAccount.ANOTHER
}

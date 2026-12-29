package com.aurora.music.data

import com.aurora.music.model.Song

/**
 * Every place this device can get music from, whatever the library is made of: the accounts and servers that are signed in,
 * the device's own files, and the catalogues that open without an account. A source outside the library speaks the ids a
 * merged library would give it, so its songs, albums and artists can be told from the library's own.
 */
class EverySource(
    private val active: () -> MediaBackend?,
    private val saved: () -> List<Session>,
    private val device: () -> MediaBackend?,
    private val build: (Session) -> MediaBackend?,
) {
    /** [backend] takes and gives ids as the rest of the app knows them. */
    class Source(val key: String, val backend: MediaBackend, val session: Session, val inLibrary: Boolean, private val plain: MediaBackend = backend) {
        val type: ServerType get() = session.type
        val isCatalogue: Boolean get() = type.isCatalogue
        // what it has was put there by the listener
        val isOwn: Boolean get() = !session.isGuest
        val label: String get() = session.typeLabel
        // whether it has hearts to give: an account's, or a signed-out catalogue's on this device
        val likes: Boolean get() = if (isOwn) plain.signedIn else plain.likesOnDevice

        // the same recording there, by the id [backend] knows it by
        suspend fun twin(song: Song): Song? = findTwin(plain, song)?.let { it.copy(id = idOf(it.id)) }
        // a song read past [backend], with the ids the rest of the app knows
        fun known(song: Song) = song.also(plain::meet).copy(id = idOf(song.id), albumId = song.albumId.ifNotBlank(::idOf), artistId = song.artistId.ifNotBlank(::idOf))
        private fun String.ifNotBlank(change: (String) -> String) = if (isBlank()) this else change(this)
        fun idOf(plainId: String) = if (backend is MergedBackend) key + MERGE_NAMESPACE_SEP + plainId else plainId
        fun plays(id: String): Long? = plain.plays(id.substringAfter(MERGE_NAMESPACE_SEP))
        fun reach(id: String): Long? = plain.reach(id.substringAfter(MERGE_NAMESPACE_SEP))
        // what it finds under a name, by its own ids, with the reach of each
        suspend fun named(query: String): List<Pair<Song, Long>> = plain.importStages().first().search(query).map { it to (plain.reach(it.id) ?: 0) }
    }

    private class Built(val active: MediaBackend, val saved: List<Session>, val sources: List<Source>)
    private var built: Built? = null
    private val ownViews = HashMap<String, MediaBackend>()

    @Synchronized fun all(): List<Source> {
        val library = active() ?: return emptyList()
        val sessions = saved()
        built?.let { if (it.active === library && it.saved == sessions) return it.sources }
        val sources = ArrayList<Source>()
        val merged = library as? MergedBackend
        for (own in merged?.sources ?: listOf(library)) {
            if (!holdsMusic(own)) continue
            val key = mergeNamespace(own.session)
            sources += Source(key, merged?.libraryView(key) ?: own, own.session, inLibrary = true, plain = own)
        }
        val accounts = (merged?.sources ?: listOf(library)).mapTo(HashSet()) { it.session.accountKey() }
        // the spotify accounts share one web player
        fun taken(type: ServerType) = sources.any { it.type == type }
        for (session in sessions.sortedBy { it.isGuest }) {
            val type = session.type
            if (!type.supportsMergedLibrary || type == ServerType.AUDIOBOOKSHELF || type == ServerType.LOCAL) continue
            if ((session.isGuest || type == ServerType.SPOTIFY) && taken(type) || !accounts.add(session.accountKey())) continue
            build(session)?.let { sources += outside(it) }
        }
        for (type in OPEN_CATALOGUES) if (!taken(type)) build(Session.guest(type, "Guest"))?.let { sources += outside(it) }
        if (!taken(ServerType.LOCAL)) device()?.let { sources += outside(it) }
        ownViews.clear()
        built = Built(library, sessions, sources)
        return sources
    }

    private fun holdsMusic(source: MediaBackend) = source.session.type != ServerType.AUDIOBOOKSHELF && (source as? LocalBackend)?.readsDevice != false

    private fun alone(source: MediaBackend) = MergedBackend(listOf(source), source.session, nested = true)

    private fun outside(source: MediaBackend) = Source(mergeNamespace(source.session), alone(source), source.session, inLibrary = false, plain = source)

    /** The source [id] belongs to when the library can't open it itself. */
    @Synchronized fun outside(id: String): MediaBackend? {
        val key = id.substringBefore(MERGE_NAMESPACE_SEP, "")
        if (key.isEmpty()) return null
        val library = active() ?: return null
        val held = (library as? MergedBackend)?.holds(id) == true
        val source = all().firstOrNull { it.key == key } ?: return null
        // a merge that leaves the device's files out still keeps aurora's own playlists under the device's name
        if (held && (source.inLibrary || id.substringAfter(MERGE_NAMESPACE_SEP).startsWith(LOCAL_PLAYLIST_PREFIX))) return null
        // a library of one source writes that source's ids without its name
        return if (source.inLibrary) ownViews.getOrPut(key) { alone(source.backend) } else source.backend
    }

    /** The source a song, album or artist comes from. */
    fun of(id: String): Source? {
        val sources = all()
        val key = id.substringBefore(MERGE_NAMESPACE_SEP, "")
        return if (key.isEmpty()) sources.singleOrNull { it.inLibrary } else sources.firstOrNull { it.key == key }
    }

    // the server an id is from, the same for all accounts on it; null for one that can't be told, as in the lists made from downloads
    fun serverOf(id: String): String? {
        val library = active()?.takeIf { !id.startsWith("cached:") && !id.startsWith("album:") } ?: return null
        val key = id.substringBefore(MERGE_NAMESPACE_SEP, "")
        val held = (library as? MergedBackend)?.sources?.map { it.session } ?: listOf(library.session)
        val session = if (key.isEmpty()) held.singleOrNull() else (held + saved() + Session.local() + OPEN_CATALOGUES.map { Session.guest(it, "Guest") }).firstOrNull { mergeNamespace(it) == key }
        return session?.let { if (it.type == ServerType.LOCAL) ON_DEVICE else sha256Hex("${it.type}|${it.server}").take(16) } ?: key.ifEmpty { null }
    }

    private companion object {
        val OPEN_CATALOGUES = ServerType.entries.filter { it.supportsGuest }
    }
}

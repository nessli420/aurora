package com.aurora.music.playback

/** A place in the car's library, under the id the car asks for it by. */
internal enum class CarSection(val id: String) {
    LIKED("cat_liked"), PLAYLISTS("cat_playlists"), ALBUMS("cat_albums"), ARTISTS("cat_artists"), DOWNLOADS("cat_downloads"),
    AUDIOBOOKS("cat_audiobooks"), PODCASTS("cat_podcasts"), RADIO("cat_radio"), MORE("cat_more");

    companion object {
        fun of(id: String): CarSection? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Which sections a car gets as tabs. It says how many it has room for when it asks for the root and may drop any beyond that,
 * so the ones that don't fit go in a More folder. The limit travels in the ids of the root and that folder,
 * which keeps two cars with different limits apart.
 */
internal object CarSections {
    /** What Android Auto has room for when it doesn't say. */
    const val DEFAULT_TABS = 4
    private const val ROOT = "root"

    /** Every section in order. A server with only books and shows has no albums or artists, and leads with what it does have. */
    fun all(spokenOnly: Boolean, audiobooks: Boolean): List<CarSection> = if (spokenOnly) listOf(
        CarSection.AUDIOBOOKS, CarSection.PODCASTS, CarSection.DOWNLOADS, CarSection.RADIO, CarSection.LIKED, CarSection.PLAYLISTS,
    ) else listOfNotNull(
        CarSection.LIKED, CarSection.PLAYLISTS, CarSection.ALBUMS, CarSection.ARTISTS, CarSection.DOWNLOADS,
        CarSection.AUDIOBOOKS.takeIf { audiobooks }, CarSection.PODCASTS, CarSection.RADIO,
    )

    fun tabs(sections: List<CarSection>, limit: Int): List<CarSection> =
        if (fits(sections, limit)) sections else sections.take(limit - 1) + CarSection.MORE

    fun more(sections: List<CarSection>, limit: Int): List<CarSection> =
        if (fits(sections, limit)) emptyList() else sections.drop(limit - 1)

    // no limit is how a client that isn't a car asks
    private fun fits(sections: List<CarSection>, limit: Int) = limit <= 0 || sections.size <= limit

    fun rootId(limit: Int): String = withLimit(ROOT, limit)
    fun moreId(limit: Int): String = withLimit(CarSection.MORE.id, limit)

    /** The limit in a root id, or null when [id] isn't a root. */
    fun rootLimit(id: String): Int? = limitIn(ROOT, id)
    fun moreLimit(id: String): Int? = limitIn(CarSection.MORE.id, id)

    private fun withLimit(id: String, limit: Int) = if (limit > 0) "${id}_$limit" else id

    private fun limitIn(name: String, id: String): Int? = when {
        id == name -> 0
        id.startsWith("${name}_") -> id.substring(name.length + 1).toIntOrNull()?.takeIf { it > 0 }
        else -> null
    }
}

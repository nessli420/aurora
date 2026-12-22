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
 * which keeps two cars with different limits apart. The folder's id also says which of the two lists the tabs are from:
 * a car asks for them once, maybe before the account is known, and keeps them when it changes.
 */
internal object CarSections {
    /** What Android Auto has room for when it doesn't say. */
    const val DEFAULT_TABS = 4
    private const val ROOT = "root"
    private const val SPOKEN = "_spoken"
    private const val MUSIC = "_music"

    /** Every section in order. A server with only books and shows has no albums or artists, and leads with what it does have. */
    fun all(spokenOnly: Boolean, audiobooks: Boolean): List<CarSection> = if (spokenOnly) listOf(
        CarSection.AUDIOBOOKS, CarSection.PODCASTS, CarSection.DOWNLOADS, CarSection.RADIO, CarSection.LIKED, CarSection.PLAYLISTS,
    ) else listOfNotNull(
        CarSection.LIKED, CarSection.PLAYLISTS, CarSection.ALBUMS, CarSection.ARTISTS, CarSection.DOWNLOADS,
        CarSection.AUDIOBOOKS.takeIf { audiobooks }, CarSection.PODCASTS, CarSection.RADIO,
    )

    fun tabs(sections: List<CarSection>, limit: Int): List<CarSection> =
        if (fits(sections, limit)) sections else sections.take(limit - 1) + CarSection.MORE

    /** The [sections] that aren't a tab, whichever list the tabs were from. */
    fun more(sections: List<CarSection>, limit: Int, tabsFrom: List<CarSection> = sections): List<CarSection> =
        sections - tabs(tabsFrom, limit).toSet()

    // no limit is how a client that isn't a car asks
    private fun fits(sections: List<CarSection>, limit: Int) = limit <= 0 || sections.size <= limit

    fun rootId(limit: Int): String = withLimit(ROOT, limit)
    fun moreId(limit: Int, spokenOnly: Boolean): String = withLimit(CarSection.MORE.id, limit) + if (spokenOnly) SPOKEN else MUSIC

    /** The limit in a root id, or null when [id] isn't a root. */
    fun rootLimit(id: String): Int? = limitIn(ROOT, id)
    fun moreLimit(id: String): Int? = limitIn(CarSection.MORE.id, id.removeSuffix(SPOKEN).removeSuffix(MUSIC))

    /** The list the tabs beside the More folder [id] are from, or null when it is an id from before they said so. */
    fun moreTabsFrom(id: String): List<CarSection>? = if (id.endsWith(SPOKEN) || id.endsWith(MUSIC)) all(id.endsWith(SPOKEN), audiobooks = true) else null

    private fun withLimit(id: String, limit: Int) = if (limit > 0) "${id}_$limit" else id

    private fun limitIn(name: String, id: String): Int? = when {
        id == name -> 0
        id.startsWith("${name}_") -> id.substring(name.length + 1).toIntOrNull()?.takeIf { it > 0 }
        else -> null
    }
}

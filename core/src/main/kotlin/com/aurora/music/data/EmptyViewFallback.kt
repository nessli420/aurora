package com.aurora.music.data

/**
 * If Home opens on an empty default feed, show the first streaming feed until the user picks one.
 */
object EmptyViewFallback {
    const val LIBRARY = "library"

    /** The view to switch to, or null to stay. [views] are the choice ids in screen order. */
    fun pick(views: List<String>, current: String, chosen: Boolean, empty: Boolean): String? =
        if (chosen || !empty || current != LIBRARY || views.firstOrNull() != LIBRARY) null
        else views.drop(1).firstOrNull()
}

val HomeData.isBlank: Boolean
    get() = newReleases.isEmpty() && recentlyPlayed.isEmpty() && mostPlayed.isEmpty() && random.isEmpty() &&
        playlists.isEmpty() && artists.isEmpty() && starred.isEmpty() && sections.all { it.items.isEmpty() }

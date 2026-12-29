package com.aurora.music.data

import com.aurora.music.model.Song

// the songs whose menus were opened last, so a lookup can take the id from a song's own file
object FileIds {
    private const val MOST = 200

    private class Offered(val song: Song) {
        @Volatile var id: String? = null
    }

    private val offered = object : LinkedHashMap<RatingSubject, Offered>() {
        override fun removeEldestEntry(eldest: Map.Entry<RatingSubject, Offered>) = size > MOST
    }

    fun offer(song: Song) = synchronized(offered) {
        val subject = song.ratingSubject()
        // a song that was downloaded meanwhile has another file
        if (offered[subject]?.song != song) offered[subject] = Offered(song)
    }

    // the file is opened once, and only when its song is looked up
    suspend fun told(subject: RatingSubject): RatingSubject {
        if (subject.mbid.isNotEmpty()) return subject
        val found = synchronized(offered) { offered[subject] } ?: return subject
        val id = found.id ?: found.song.withFileId().mbid.also { found.id = it }
        return subject.copy(mbid = id)
    }
}

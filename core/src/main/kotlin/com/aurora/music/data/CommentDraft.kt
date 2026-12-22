package com.aurora.music.data

import com.aurora.music.model.Song

/** The song, the service and, where comments are timed, the moment a comment is for. */
data class CommentTarget(val song: Song, val source: ServerType, val atMs: Long) {
    fun sameAs(song: Song, source: ServerType?) = this.song.id == song.id && this.source == source

    companion object {
        fun at(song: Song, source: ServerType, positionMs: Long) =
            CommentTarget(song, source, if (source.timedComments) positionMs.coerceAtLeast(0) else -1)
    }
}

/** A comment being written. Its first letter fixes where it goes, so the next song can start before it is posted. */
data class CommentDraft(
    val text: String = "",
    val target: CommentTarget? = null,
    val sending: Boolean = false,
    val failed: Boolean = false,
) {
    val ready: Boolean get() = target != null && text.isNotBlank() && !sending

    /** [here] is the song on screen; it only counts for a new comment. */
    fun write(text: String, here: CommentTarget?): CommentDraft = when {
        sending -> this
        text.isEmpty() -> CommentDraft()
        else -> (target ?: here)?.let { copy(text = text, target = it) } ?: this
    }

    /** Picking another service takes the comment along, but never to another song. */
    fun moveTo(there: CommentTarget): CommentDraft =
        if (sending || target == null || target.song.id != there.song.id || target.source == there.source) this else copy(target = there)
}

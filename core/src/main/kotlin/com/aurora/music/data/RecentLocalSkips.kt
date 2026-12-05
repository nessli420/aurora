package com.aurora.music.data

/** Final skip events from this run of Listening Insights. Player reads never open the Insights store. */
class RecentLocalSkips {
    private val plays = LinkedHashMap<String, PlayEvent>()

    @Synchronized
    fun update(play: DetailedPlay) {
        if (play.imported || play.ending != PlayEnding.SKIPPED) {
            plays.remove(play.id)
            return
        }
        val track = play.track
        plays[play.id] = PlayEvent(
            track.songId, track.title, track.artist, album = "", albumId = "", artistId = "", artworkUrl = "",
            durationSec = track.durationSec, timestamp = play.endedAt, listenedMs = play.listenedMs, ending = PlayEnding.SKIPPED,
        )
        if (plays.size > 200) plays.remove(plays.minBy { it.value.timestamp }.key)
    }

    @Synchronized
    fun snapshot(): List<PlayEvent> = plays.values.sortedByDescending { it.timestamp }

    @Synchronized
    fun clear() = plays.clear()
}

package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** How long to wait before asking again for a page that failed [failures] times in a row. */
fun pageRetryPause(failures: Int): Long = if (failures > 3) 15_000L else 1_000L shl failures

/** The next page of a queue that fills up in the background; a short outage is waited out, a long one ends the queue there. */
suspend fun patientPage(load: suspend () -> List<Song>): List<Song> = withTimeoutOrNull(60_000) {
    var failures = 0
    var page = attempt(null) { load() }
    while (page == null) {
        delay(pageRetryPause(++failures))
        page = attempt(null) { load() }
    }
    page
}.orEmpty()

/** Whether a list that was just opened goes on; offline it shows what is on this device, and that is all of it. */
fun DetailData.hasMore(offline: Boolean): Boolean = !offline && tracks.size < info.songCount

/** The list with its next page and whether more is to come; a null page failed, so it still is. */
fun DetailData.withPage(page: List<Song>?): Pair<DetailData, Boolean> {
    val all = tracks + page.orEmpty()
    return copy(tracks = all) to (page == null || page.isNotEmpty() && all.size < info.songCount)
}

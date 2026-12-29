package com.aurora.music.ui.rating

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.SongRatings

// what the rating sheet is opened for; [song] is null for an album, [album] for a song without one
data class RateRequest(val song: RatingSubject?, val album: RatingSubject?, val artworkUrl: String = "")

val LocalSongRatings = staticCompositionLocalOf<SongRatings?> { null }

// opens the rating sheet; null while neither musicbrainz nor listenbrainz is connected
val LocalRate = compositionLocalOf<((RateRequest) -> Unit)?> { null }

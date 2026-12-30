package com.aurora.music.ui.rating

import com.aurora.music.R
import com.aurora.music.data.remote.SignInPage
import com.aurora.music.localization.appString

// what the browser shows after the musicbrainz sign-in; null while aurora still has to finish it
internal fun signInPage(worked: Boolean?): SignInPage {
    val (title, text) = when (worked) {
        null -> R.string.musicbrainz_page_almost to R.string.musicbrainz_page_almost_text
        true -> R.string.musicbrainz_page_connected to R.string.musicbrainz_page_connected_text
        false -> R.string.musicbrainz_page_failed to R.string.musicbrainz_page_failed_text
    }
    return SignInPage(appString(title), appString(text), appString(R.string.musicbrainz_page_open))
}

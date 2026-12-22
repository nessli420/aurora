package com.aurora.music.viewmodel

import com.aurora.music.R
import com.aurora.music.data.MediaAccountExpiredException
import com.aurora.music.data.Session
import com.aurora.music.localization.appString

fun loadErrorText(error: Throwable, session: Session?): String = when {
    error is MediaAccountExpiredException && session != null -> appString(R.string.library_sign_in_again, session.typeLabel)
    else -> appString(R.string.text_could_not_load_songs_check_your_library_connection_65bfc8)
}

package com.aurora.music.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import com.aurora.music.R
import com.aurora.music.localization.appString

/** Opens a system picker. A TV box or a managed phone can be without one, and then a message says so. */
fun <I> ActivityResultLauncher<I>.launchOrTell(context: Context, input: I) {
    try {
        launch(input)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, appString(R.string.text_no_file_picker_is_available_enable_a_files_app_and_try_again_3fdf0a), Toast.LENGTH_LONG).show()
    }
}

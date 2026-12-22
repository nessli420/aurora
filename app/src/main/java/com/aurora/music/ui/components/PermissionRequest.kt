package com.aurora.music.ui.components

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

// an instant denial means android no longer shows the prompt; a request that was only cancelled brings no answers
internal fun promptSuppressed(answers: Map<String, Boolean>, waitedMs: Long): Boolean =
    answers.isNotEmpty() && answers.values.none { it } && waitedMs < 400

// one of the permissions is enough; once android no longer asks, the app's page in the system settings opens instead
@Composable
fun rememberPermissionRequest(vararg permissions: String, onAnswer: (Boolean) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    var askedAt by remember { mutableLongStateOf(0L) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (promptSuppressed(answers, SystemClock.elapsedRealtime() - askedAt)) runCatching {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        onAnswer(answers.values.any { it })
    }
    return {
        askedAt = SystemClock.elapsedRealtime()
        launcher.launch(arrayOf(*permissions))
    }
}

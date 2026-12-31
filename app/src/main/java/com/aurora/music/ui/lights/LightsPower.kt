package com.aurora.music.ui.lights

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

// the lights only move while the app is in front
@Composable
internal fun rememberLightsAwake(): Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var awake by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val watcher = LifecycleEventObserver { source, _ -> awake = source.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(watcher)
        onDispose { lifecycle.removeObserver(watcher) }
    }
    return awake
}

// animations removed in the system settings, or the battery saver is on
@Composable
internal fun rememberLightsStill(): Boolean {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val power = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    fun read() = power?.isPowerSaveMode == true || !ValueAnimator.areAnimatorsEnabled()
    var still by remember(power) { mutableStateOf(read()) }
    DisposableEffect(context, lifecycle) {
        val saver = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) { still = read() } }
        ContextCompat.registerReceiver(context, saver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        // the animation setting has no broadcast, but nobody changes it without leaving the app
        val back = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) still = read() }
        lifecycle.addObserver(back)
        onDispose { context.unregisterReceiver(saver); lifecycle.removeObserver(back) }
    }
    return still
}

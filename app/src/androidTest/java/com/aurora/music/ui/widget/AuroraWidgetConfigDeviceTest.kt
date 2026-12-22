package com.aurora.music.ui.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class AuroraWidgetConfigDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun aWidgetThatDoesNotExistClosesTheScreenAndNothingElse() {
        for (id in listOf(999_999, AppWidgetManager.INVALID_APPWIDGET_ID)) {
            val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, AuroraWidgetConfigActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (!activity.isDestroyed && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
            assertTrue("widget $id", activity.isDestroyed)
        }
    }
}

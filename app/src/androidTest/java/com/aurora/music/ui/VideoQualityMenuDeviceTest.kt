package com.aurora.music.ui

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.ui.screens.player.VideoQualityControl
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class VideoQualityMenuDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    // the controls over a video leave after three seconds, and an open menu with them unless it says that it is open
    @Test fun anOpenMenuSaysSoUntilAChoiceIsMadeOrTheVideoIsGone() {
        val open = CopyOnWriteArrayList<Boolean>()
        val chosen = CopyOnWriteArrayList<Int?>()
        val video = mutableStateOf(true)
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setContent { if (video.value) VideoQualityControl(720, { chosen += it }, onExpandedChange = { open += it }) }
            }
            click("720p")
            await("the open menu to be told") { open.last() }
            click("1080p")
            await("the choice") { chosen.toList() == listOf<Int?>(1080) }
            await("the closed menu to be told") { !open.last() }

            await("the menu to leave") { find("1080p") == null }
            click("720p")
            await("the menu to be told again") { open.last() }
            instrumentation.runOnMainSync { video.value = false }
            await("the menu to go with the video") { !open.last() }
            assertEquals(listOf<Int?>(1080), chosen.toList())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun find(label: String): AccessibilityNodeInfo? {
        fun search(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            node.takeIf { it.isVisibleToUser && it.text?.toString() == label } ?: (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::search) }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::search)
    }

    private fun click(label: String) = await("a click on $label") {
        generateSequence(find(label)) { it.parent }.firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Waited in vain for $what" }
            SystemClock.sleep(50)
        }
    }
}

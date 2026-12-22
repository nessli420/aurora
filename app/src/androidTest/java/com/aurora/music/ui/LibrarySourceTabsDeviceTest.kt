package com.aurora.music.ui

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.R
import com.aurora.music.data.ALL_LIBRARY_VIEW
import com.aurora.music.data.LibraryViewChoice
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.library.LibrarySourceTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySourceTabsDeviceTest {
    @Test fun allIsLeftOfLocalAndServersAndCanBeSelectedDirectly() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        val selected = mutableStateOf("spotify")
        val selections = mutableListOf<String>()
        val views = listOf(LibraryViewChoice(ALL_LIBRARY_VIEW, "All"), LibraryViewChoice("library", "Local & Servers"),
            LibraryViewChoice("spotify", "Spotify"))
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    LibrarySourceTabs(views, selected.value) { id ->
                        selections.add(id)
                        selected.value = id
                    }
                }
            }
            val automation = instrumentation.uiAutomation
            fun tab(label: String): AccessibilityNodeInfo {
                fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                    if (node.text?.toString() == label) return node
                    return (0 until node.childCount).firstNotNullOfOrNull { index -> node.getChild(index)?.let(::find) }
                }
                val deadline = SystemClock.uptimeMillis() + 5_000
                do {
                    val root = automation.rootInActiveWindow
                    if (root?.packageName?.toString() == activity.packageName) {
                        var node = find(root)
                        while (node != null) {
                            if (node.isSelected || node.isClickable) return node
                            node = node.parent
                        }
                    }
                    SystemClock.sleep(50)
                } while (SystemClock.uptimeMillis() < deadline)
                error("Missing source tab '$label' in the active window (${automation.rootInActiveWindow?.packageName})")
            }
            val allLabel = appString(R.string.text_all_6a7208)
            val all = tab(allLabel)
            val local = tab("Local & Servers")
            assertTrue(Rect().also(all::getBoundsInScreen).right <= Rect().also(local::getBoundsInScreen).left)
            assertTrue(all.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            automation.waitForIdle(250, 5_000)
            instrumentation.runOnMainSync { assertEquals(listOf(ALL_LIBRARY_VIEW), selections) }
            // the screen reader's view of the page follows a little later
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (!tab(allLabel).isSelected) {
                assertTrue("The tab is not marked as selected", SystemClock.uptimeMillis() < deadline)
                SystemClock.sleep(50)
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}

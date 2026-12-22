package com.aurora.music.ui

import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsPaneBackDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun navigator(start: String, vararg pages: String) = NavHostController(instrumentation.targetContext).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        graph = createGraph(start) { (listOf(start) + pages).forEach { composable(it) {} } }
    }

    @Test fun backFromAPageAloneBesideTheListLeavesTheSettings() = instrumentation.runOnMainSync {
        val main = navigator("home", "settings", "output").apply { navigate("settings") }
        val pane = navigator("playback", "output")
        val beside = SettingsNav(pane, main)
        beside.navigate("output")
        beside.popBackStack()
        assertEquals("playback", pane.currentDestination?.route)
        assertEquals("settings", main.currentDestination?.route)
        beside.popBackStack()
        assertEquals("playback", pane.currentDestination?.route)
        assertEquals("home", main.currentDestination?.route)

        main.navigate("settings")
        main.navigate("output")
        SettingsNav(main, main).popBackStack()
        assertEquals("settings", main.currentDestination?.route)
    }
}

package com.aurora.music.ui.testing

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.runInternalSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.test.StandardTestDispatcher

// the library's own runner lets other threads change the page while it is drawn and then loses updates, the app never does
@OptIn(ExperimentalTestApi::class, InternalTestApi::class, InternalComposeUiApi::class)
internal fun runPageTest(size: Size = Size(1024f, 768f), density: Density = Density(1f), block: SkikoComposeUiTest.() -> Unit) =
    runInternalSkikoComposeUiTest(width = size.width.toInt(), height = size.height.toInt(), density = density,
        coroutineDispatcher = StandardTestDispatcher(), block = block)

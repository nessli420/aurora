package com.aurora.music.ui.layout

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max

/** The height of a card whose artwork is as high as itself: [least], or what its [lines] of text need when the listener reads in a large size. */
@Composable
internal fun cardHeight(least: Dp, vararg lines: TextStyle, padding: Dp = 8.dp): Dp = LocalDensity.current.cardHeight(least, lines.asList(), padding)

internal fun Density.cardHeight(least: Dp, lines: List<TextStyle>, padding: Dp = 8.dp): Dp =
    // through the font size, because android grows large text less and compose keeps the lines in proportion
    max(least, lines.fold(padding) { sum, line -> sum + line.fontSize.toDp() * (line.lineHeight.value / line.fontSize.value) })

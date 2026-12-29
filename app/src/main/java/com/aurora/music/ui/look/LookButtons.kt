package com.aurora.music.ui.theme

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape
import com.aurora.music.data.PageLayout
import com.aurora.music.data.ThemeStyle

// what a layout changes about the buttons in both apps; paper and glass keep their own

@Composable
private fun ownButtons(): Boolean = !isClassicLook() && LocalUiPrefs.current.themeStyle.let { it != ThemeStyle.PAPER && it != ThemeStyle.GLASS }

@Composable
internal fun lookButtonShape(shape: Shape): Shape = if (ownButtons() && look() == PageLayout.CONSOLE) MaterialTheme.shapes.small else shape

// the strongest action is inverse, as on the layouts' own pages; cover keeps the accent
@Composable
internal fun lookPrimaryColors(): ButtonColors? = if (!ownButtons() || isCoverLook()) null
    else MaterialTheme.colorScheme.let { ButtonDefaults.buttonColors(containerColor = it.inverseSurface, contentColor = it.inverseOnSurface) }

@Composable
internal fun lookQuietColors(): ButtonColors? = if (!ownButtons()) null
    else MaterialTheme.colorScheme.onSurface.let { ButtonDefaults.filledTonalButtonColors(containerColor = it.copy(alpha = 0.1f), contentColor = it) }

// only console draws the line of an outlined button
@Composable
internal fun lookOutlineColors(): ButtonColors? = if (look() == PageLayout.CONSOLE) null else lookQuietColors()

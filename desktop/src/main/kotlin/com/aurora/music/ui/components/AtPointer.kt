package com.aurora.music.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.round

// a menu where the pointer is, which counts from the left in every language
@Composable
internal fun BoxScope.AtPointer(at: Offset, menu: @Composable () -> Unit) = Box(Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset { at.round() }) { menu() }

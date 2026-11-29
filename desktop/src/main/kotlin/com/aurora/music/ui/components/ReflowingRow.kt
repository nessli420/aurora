package com.aurora.music.ui.components

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.unit.Dp

@OptIn(ExperimentalSharedTransitionApi::class)
private val reflowBounds = BoundsTransform { _, _ -> spring(stiffness = Spring.StiffnessMedium) }

// Keep the motion relative to this row so scrolling the page never animates its contents.
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ReflowingRow(
    horizontalGap: Dp,
    verticalGap: Dp,
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.(itemMotion: Modifier) -> Unit,
) {
    Box(modifier) {
        LookaheadScope {
            FlowRow(
                Modifier.fillMaxWidth().animateContentSize(spring(stiffness = Spring.StiffnessMedium)),
                horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                verticalArrangement = Arrangement.spacedBy(verticalGap),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                content(Modifier.animateBounds(this@LookaheadScope, boundsTransform = reflowBounds))
            }
        }
    }
}

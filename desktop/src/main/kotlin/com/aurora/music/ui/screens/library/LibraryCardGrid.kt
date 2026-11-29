package com.aurora.music.ui.screens.library

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.layout.PageMetrics

@Composable
internal fun LibraryCardGrid(
    minWidth: Dp,
    bottom: Dp,
    count: Int,
    key: (Int) -> Any,
    headers: LazyGridScope.() -> Unit = {},
    card: @Composable (Int) -> Unit,
) {
    val insets = LocalLibInsets.current
    val gap = PageMetrics.ShelfSpacing
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = (maxWidth - insets.start - insets.end).coerceAtLeast(0.dp)
        val columns = ((room + gap) / (minWidth + gap)).toInt().coerceAtLeast(1)
        val visibleColumns by animateFloatAsState(columns.toFloat(), spring(stiffness = Spring.StiffnessMedium), label = "libraryCardColumns")
        val cardWidth = ((room + gap) / visibleColumns - gap).coerceAtLeast(0.dp)
        LazyVerticalGrid(
            GridCells.Fixed(columns), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = insets.start, end = insets.end, top = 8.dp, bottom = bottom),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            headers()
            items(count, key = key, contentType = { "card" }) { index ->
                // Lazy placement follows the same card across rows. Keep its cover resizing between slot widths too.
                Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = spring(stiffness = Spring.StiffnessMedium))
                    .wrapContentWidth(Alignment.Start, unbounded = true).width(cardWidth)) { card(index) }
            }
        }
    }
}

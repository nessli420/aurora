package com.aurora.music.ui.artwork

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.components.coverCorner
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.theme.paperClip

@Composable
internal fun LikedSongsArtwork(modifier: Modifier = Modifier, corner: Dp = 10.dp) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.testTag("liked-songs-artwork").paperClip(RoundedCornerShape(if (isLightsTheme() && corner > 10.dp) coverCorner(corner) else corner))
            .background(Brush.linearGradient(listOf(colors.primary.copy(alpha = 0.85f), colors.tertiary.copy(alpha = 0.85f)))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Favorite, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.fillMaxSize(0.5f))
    }
}

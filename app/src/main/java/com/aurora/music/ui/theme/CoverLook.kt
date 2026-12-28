package com.aurora.music.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.data.BarStyle
import com.aurora.music.data.PageLayout
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.UiPrefs

// the parts of the app that each have a style of their own
enum class AppPart { MAIN, SEARCH, BARS, PLAYER, DETAIL, SETTINGS, OTHER }

fun UiPrefs.isCover(part: AppPart): Boolean = when (part) {
    AppPart.MAIN -> pageLayout == PageLayout.COVER
    AppPart.SEARCH -> searchLayout == PageLayout.COVER
    AppPart.BARS -> bars == BarStyle.COVER
    AppPart.PLAYER -> playerStyle == PlayerStyle.COVER
    AppPart.DETAIL -> detailStyle == PageLayout.COVER
    AppPart.SETTINGS -> settingsStyle == PageLayout.COVER
    AppPart.OTHER -> otherStyle == PageLayout.COVER
}

private val LocalCoverLook = compositionLocalOf { false }

// whether the part this is drawn in is set to cover
@Composable
@ReadOnlyComposable
fun isCoverLook(): Boolean = LocalCoverLook.current

@Composable
@ReadOnlyComposable
fun coverSongs(): Boolean = LocalUiPrefs.current.songListStyle == PageLayout.COVER

// shared pieces inside take the style of [part]; the type and corners follow it too
@Composable
fun PartLook(part: AppPart, retype: Boolean = part == AppPart.DETAIL || part == AppPart.SETTINGS || part == AppPart.OTHER, content: @Composable () -> Unit) {
    val prefs = LocalUiPrefs.current
    val cover = prefs.isCover(part)
    // the other parts have cover pages that set their own type
    val restyled = cover && retype
    val type = remember(restyled, prefs.fontScale, prefs.themeStyle, prefs.typeface) { auroraTypography(prefs.fontScale, prefs.themeStyle, prefs.typeface, restyled) }
    MaterialTheme(MaterialTheme.colorScheme, MaterialTheme.shapes, type) { CompositionLocalProvider(LocalCoverLook provides cover, content = content) }
}

// a filled block in the classic look; in cover its content sits bare on the page, [edge] away from the block's own side
@Composable
fun Modifier.block(shape: Shape, fill: Color = MaterialTheme.colorScheme.surfaceContainerHigh, edge: Dp = 4.dp, horizontal: Dp = 16.dp, vertical: Dp = horizontal, press: Modifier = Modifier): Modifier =
    if (isCoverLook()) paperClip(RoundedCornerShape(10.dp)).then(press).padding(horizontal = edge, vertical = vertical * 0.75f)
    else paperClip(shape).background(fill).then(press).padding(horizontal = horizontal, vertical = vertical)

@Composable
fun Modifier.block(shape: Shape, fill: Brush, edge: Dp = 4.dp, horizontal: Dp = 16.dp, vertical: Dp = horizontal, press: Modifier = Modifier): Modifier =
    if (isCoverLook()) block(shape, Color.Transparent, edge, horizontal, vertical, press)
    else paperClip(shape).background(fill).then(press).padding(horizontal = horizontal, vertical = vertical)

// a theme panel outside cover, nothing in it
@Composable
fun Modifier.panel(shape: Shape): Modifier = if (isCoverLook()) this else auroraPanel(shape)

// the space beside a page's content, which cover keeps the same everywhere
@Composable
@ReadOnlyComposable
fun pageSide(classic: Dp): Dp = if (isCoverLook()) 20.dp else classic

// text that sat on a filled block goes back to the page's own ink in cover
@Composable
@ReadOnlyComposable
fun blockInk(classic: Color): Color = if (isCoverLook()) MaterialTheme.colorScheme.onSurface else classic

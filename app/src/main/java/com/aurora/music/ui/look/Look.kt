package com.aurora.music.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.aurora.music.data.PageLayout
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.AppStrings
import com.aurora.music.ui.screens.home.spotSurface

// the parts of the app that each have a style of their own; song lists have theirs wherever they are
enum class AppPart { MAIN, SEARCH, BARS, PLAYER, DETAIL, SETTINGS, OTHER }

fun UiPrefs.look(part: AppPart): Int = when (part) {
    AppPart.MAIN -> pageLayout
    AppPart.SEARCH -> searchStyle
    AppPart.BARS -> barStyle
    AppPart.PLAYER -> playerStyle
    AppPart.DETAIL -> detailStyle
    AppPart.SETTINGS -> settingsStyle
    AppPart.OTHER -> otherStyle
}

private val LocalLook = compositionLocalOf { PageLayout.CLASSIC }

private val LocalRestyled = compositionLocalOf { false }

// the layout of the part this is drawn in
@Composable
@ReadOnlyComposable
fun look(): Int = LocalLook.current

// for pieces that are also drawn inside a page that belongs to one layout, which arranges them itself
@Composable
@ReadOnlyComposable
fun restyledLook(): Int = if (LocalRestyled.current) look() else PageLayout.CLASSIC

@Composable
@ReadOnlyComposable
fun songLook(): Int = LocalUiPrefs.current.songListStyle

@Composable
@ReadOnlyComposable
fun isClassicLook(): Boolean = look() == PageLayout.CLASSIC

@Composable
@ReadOnlyComposable
fun isCoverLook(): Boolean = look() == PageLayout.COVER

// cover and drift put their content on the page itself, without boxes
@Composable
@ReadOnlyComposable
fun isBareLook(): Boolean = look().let { it == PageLayout.COVER || it == PageLayout.DRIFT }

// shared pieces inside take the style of [part]; the type and corners follow it too
@Composable
fun PartLook(part: AppPart, retype: Boolean = part == AppPart.DETAIL || part == AppPart.SETTINGS || part == AppPart.OTHER, content: @Composable () -> Unit) {
    val prefs = LocalUiPrefs.current
    val look = prefs.look(part)
    // the other parts have pages per layout that set their own type
    val restyled = if (retype) look else PageLayout.CLASSIC
    val type = remember(restyled, prefs.fontScale, prefs.themeStyle, prefs.typeface) { auroraTypography(prefs.fontScale, prefs.themeStyle, prefs.typeface).forLook(restyled, prefs.themeStyle) }
    val shapes = remember(restyled, prefs.cornerStyle, prefs.themeStyle) { auroraShapes(prefs.cornerStyle, prefs.themeStyle).forLook(restyled, prefs) }
    MaterialTheme(MaterialTheme.colorScheme, shapes, type) { CompositionLocalProvider(LocalLook provides look, LocalRestyled provides retype, content = content) }
}

// their texts can end in a sign without a width, which tight letters make narrower than nothing, so skia breaks the line too early
internal fun joinedLetters(): Boolean = AppStrings.locale.language in setOf("ar", "ur", "hi")

private fun Typography.forLook(look: Int, theme: Int): Typography {
    // aero, paper and the northern lights choose the weight of a heading themselves
    fun TextStyle.heavy(weight: FontWeight, tight: Float) = if (theme == ThemeStyle.AERO || theme == ThemeStyle.PAPER || theme == ThemeStyle.LIGHTS) this
        else copy(fontWeight = weight, letterSpacing = if (theme == ThemeStyle.RETRO || joinedLetters()) letterSpacing else tight.em)
    fun headings(weight: FontWeight, tight: Float) = copy(
        displayLarge = displayLarge.heavy(weight, tight), displayMedium = displayMedium.heavy(weight, tight), displaySmall = displaySmall.heavy(weight, tight),
        headlineLarge = headlineLarge.heavy(weight, tight), headlineMedium = headlineMedium.heavy(weight, tight), headlineSmall = headlineSmall.heavy(weight, tight),
        titleLarge = titleLarge.heavy(weight, tight),
    )
    fun TextStyle.sized(by: Float) = copy(fontSize = fontSize * by, lineHeight = lineHeight * by)
    fun TextStyle.calm() = copy(fontFamily = calmFamily(fontFamily))
    return when (look) {
        PageLayout.SPOTLIGHT -> headings(FontWeight.Black, -0.01f).run { copy(titleMedium = titleMedium.heavy(FontWeight.Bold, 0f), titleSmall = titleSmall.heavy(FontWeight.Bold, 0f)) }
        PageLayout.CONSOLE -> headings(FontWeight.Black, 0f).run { copy(titleMedium = titleMedium.heavy(FontWeight.SemiBold, 0f), titleSmall = titleSmall.heavy(FontWeight.SemiBold, 0f)) }
        PageLayout.DRIFT -> headings(FontWeight.ExtraBold, -0.03f).run { copy(titleMedium = titleMedium.heavy(FontWeight.Bold, 0f), titleSmall = titleSmall.heavy(FontWeight.Bold, 0f)) }
        PageLayout.COVER -> Typography(
            displayLarge.calm(), displayMedium.calm(), displaySmall.calm(), headlineLarge.calm(), headlineMedium.calm(), headlineSmall.calm().sized(20f / 19f),
            titleLarge.calm().sized(10f / 9f), titleMedium.calm(), titleSmall.calm(), bodyLarge.calm(), bodyMedium.calm(), bodySmall.calm().sized(13f / 12f),
            labelLarge.calm(), labelMedium.calm(), labelSmall.calm(),
        )
        else -> this
    }
}

// dialogs and sheets take the largest corner
private fun Shapes.forLook(look: Int, prefs: UiPrefs): Shapes = if (prefs.themeStyle != ThemeStyle.AURORA) this else when (look) {
    PageLayout.CONSOLE -> copy(extraLarge = RoundedCornerShape(cornerDp(prefs.cornerStyle, 22.dp).coerceAtMost(28.dp)))
    PageLayout.COVER -> copy(extraLarge = RoundedCornerShape(cornerDp(prefs.cornerStyle, 20.dp).coerceAtMost(32.dp)))
    PageLayout.SPOTLIGHT, PageLayout.DRIFT -> copy(extraLarge = RoundedCornerShape(cornerDp(prefs.cornerStyle, 32.dp).coerceAtMost(40.dp)))
    else -> this
}

@Composable
fun themedCorner(base: Dp): Dp = LocalUiPrefs.current.let { if (it.themeStyle == ThemeStyle.AURORA) cornerDp(it.cornerStyle, base) else if (it.themeStyle == ThemeStyle.LIGHTS) cornerDp(it.cornerStyle, base * .6f) else base }

@Composable
private fun panelShape(): Shape = if (LocalUiPrefs.current.themeStyle != ThemeStyle.AURORA) MaterialTheme.shapes.large
    else RoundedCornerShape(if (look() == PageLayout.CONSOLE) themedCorner(22.dp).coerceAtMost(28.dp) else themedCorner(24.dp).coerceAtMost(36.dp))

// the outlined surface that spotlight groups and console modules share
@Composable
fun Modifier.lookPanel(): Modifier = spotSurface(panelShape(), outlined = true)

// the one coloured block of a page, in the accent when there is no cover to take it from
@Composable
fun leadTint(from: Color = MaterialTheme.colorScheme.primary): Color = MaterialTheme.colorScheme.background.let { lerp(it, from, if (it.luminance() < 0.5f) 0.38f else 0.22f) }

@Composable
fun Modifier.leadPanel(tint: Color = leadTint()): Modifier = paperFrame(panelShape(), { background(tint) }, fill = tint)

// a filled block in classic, a panel in spotlight and console; the bare looks leave it on the page, [edge] away from the block's own side
@Composable
fun Modifier.block(shape: Shape, fill: Color = MaterialTheme.colorScheme.surfaceContainerHigh, edge: Dp = 4.dp, horizontal: Dp = 16.dp, vertical: Dp = horizontal, press: Modifier = Modifier): Modifier = when {
    isClassicLook() -> paperClip(shape).background(fill).then(press).padding(horizontal = horizontal, vertical = vertical)
    isBareLook() -> bare(edge, vertical, press)
    else -> lookPanel().then(press).padding(horizontal = horizontal, vertical = vertical)
}

@Composable
fun Modifier.block(shape: Shape, fill: Brush, edge: Dp = 4.dp, horizontal: Dp = 16.dp, vertical: Dp = horizontal, press: Modifier = Modifier): Modifier = when {
    isClassicLook() -> paperClip(shape).background(fill).then(press).padding(horizontal = horizontal, vertical = vertical)
    isBareLook() -> bare(edge, vertical, press)
    else -> leadPanel().then(press).padding(horizontal = horizontal, vertical = vertical)
}

// drift's margin is 4 wider than cover's
@Composable
private fun Modifier.bare(edge: Dp, vertical: Dp, press: Modifier): Modifier =
    paperClip(RoundedCornerShape(10.dp)).then(press).padding(horizontal = if (edge > 0.dp && look() == PageLayout.DRIFT) edge + 4.dp else edge, vertical = vertical * 0.75f)

// a theme panel, or what the look has instead of one
@Composable
fun Modifier.panel(shape: Shape): Modifier = when {
    isClassicLook() -> auroraPanel(shape)
    isBareLook() -> this
    else -> lookPanel()
}

// the space beside a page's content, which every look but classic keeps the same on all its pages
@Composable
@ReadOnlyComposable
fun pageSide(classic: Dp): Dp = when (look()) {
    PageLayout.CLASSIC -> classic
    PageLayout.CONSOLE -> 16.dp
    PageLayout.DRIFT -> 24.dp
    else -> 20.dp
}

// the space beside a block; the bare looks add its [edge] to that themselves
@Composable
@ReadOnlyComposable
fun blockSide(classic: Dp): Dp = if (isBareLook()) 16.dp else pageSide(classic)

// text on a filled block goes back to the page's own ink outside classic
@Composable
@ReadOnlyComposable
fun blockInk(classic: Color): Color = if (isClassicLook()) classic else MaterialTheme.colorScheme.onSurface

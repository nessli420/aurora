package com.aurora.music.ui.rating

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.Autoplay
import com.aurora.music.data.PageLayout
import com.aurora.music.data.RatingAccounts
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SongRatings
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.components.STARS_BY_POINTER
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.paperClip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val STARS = 5
private const val LOOK_AFTER_MS = 400L

// lets an open page notice a match that is saved after it asked
class LiveRatings(private val ratings: SongRatings) : SongRatings by ratings {
    private var matches by mutableIntStateOf(0)

    override fun known(subject: RatingSubject) = matches.let { ratings.known(subject) }
    override suspend fun find(subject: RatingSubject) = ratings.find(subject).also { matches++ }
    override fun choose(subject: RatingSubject, target: RatingTarget) {
        ratings.choose(subject, target)
        matches++
    }
    override fun chooseNone(subject: RatingSubject) {
        ratings.chooseNone(subject)
        matches++
    }
}

// stations, episodes, chapters and mixes are no songs
internal fun Song.canBeRated() = Autoplay.follows(this) && title.isNotBlank() && artist.isNotBlank()

@Composable
internal fun RateMenuItem(request: RateRequest?, close: () -> Unit, pointer: Boolean = STARS_BY_POINTER) {
    val open = LocalRate.current ?: return
    val ratings = LocalSongRatings.current ?: return
    // the row waits greyed out while it isn't known who made an album
    val subject = request?.run { song ?: album }
    var target by remember(ratings, subject) { mutableStateOf(subject?.let(ratings::known)) }
    var looking by remember(ratings, subject) { mutableStateOf(target == null) }
    LaunchedEffect(ratings, subject) {
        if (!looking || subject == null) return@LaunchedEffect
        // a menu opened for something else is mostly gone by then
        delay(LOOK_AFTER_MS)
        target = (withContext(Dispatchers.Default) { ratings.find(subject) } as? RatingMatch.Found)?.target
        looking = false
    }
    val starred = ratings.takesStars()
    val match = target.takeIf { starred }
    val stars = ratings.starsOf(match, LOOK_AFTER_MS)
    // what a click or enter would set, 0 while nothing is pointed at
    var aimed by remember(subject) { mutableIntStateOf(0) }
    val shown = if (aimed > 0) aimed else stars
    // a menu can open right under the pointer, so until that moves a click means the row and no star
    var moved by remember(subject) { mutableStateOf(false) }
    var row by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val set = { star: Int -> close(); if (match != null) ratings.rate(match, star) }
    val sheet = { close(); if (request != null) open(request) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val spoken = appString(R.string.rate_menu_stars, shown)
    val label = appString(R.string.rate_menu_rate)
    // a menu row ends at 280 dp by itself, which would break a longer word beside the stars
    val room = if (!pointer || !starred) 0.dp
        else with(LocalDensity.current) { rememberTextMeasurer().measure(label, MaterialTheme.typography.labelLarge).size.width.toDp() } + 204.dp
    DropdownMenuItem(
        text = { Text(label) },
        onClick = sheet,
        enabled = request != null,
        leadingIcon = { Icon(Icons.Filled.Star, null) },
        trailingIcon = when {
            pointer && starred -> ({
                val light by animateFloatAsState(if (match != null) 1f else if (looking) 0.4f else 0f, Motion.state(), label = "stars")
                fun starAt(x: Float, width: Int) = (x / width * STARS).toInt().coerceIn(0, STARS - 1).let { if (rtl) STARS - it else it + 1 }
                Stars(shown, 26.dp, Modifier.height(48.dp).graphicsLayer { alpha = light }
                    .then(if (match == null) Modifier else Modifier.pointerHoverIcon(PointerIcon.Hand)
                        .pointerInput(match, close, rtl) { detectTapGestures { if (moved) set(starAt(it.x, size.width)) else sheet() } }
                        .pointerInput(match, rtl) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (moved) aimed = if (event.type == PointerEventType.Exit) 0 else starAt(event.changes.first().position.x, size.width)
                                }
                            }
                        }))
            })
            !pointer && stars > 0 -> ({
                Row(Modifier.clearAndSetSemantics {}, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    Count(stars)
                    Icon(Icons.Filled.Star, null, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
                }
            })
            else -> null
        },
        modifier = Modifier.widthIn(min = room).onGloballyPositioned { row = it }.pointerInput(subject) {
            awaitPointerEventScope {
                var first: Offset? = null
                while (!moved) {
                    // its place in the window, as the row itself moves while the menu opens
                    val at = awaitPointerEvent(PointerEventPass.Initial).changes.first().position.let { row?.localToWindow(it) ?: it }
                    moved = (at - (first ?: at.also { first = it })).getDistance() > 8.dp.toPx()
                }
            }
        }.then(if (match == null) Modifier else Modifier.semantics {
            if (shown > 0) stateDescription = spoken
            if (pointer) {
                progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 0f..STARS.toFloat(), STARS - 1)
                setProgress { ratings.rate(match, it.roundToInt().coerceIn(0, STARS)); true }
            }
        }.onFocusChanged { if (!it.hasFocus) aimed = 0 }.onPreviewKeyEvent { event ->
            val digit = event.utf16CodePoint - '0'.code
            val step = when (event.key) { Key.DirectionRight -> 1; Key.DirectionLeft -> -1; else -> 0 } * if (rtl) -1 else 1
            when {
                // with one of these held it is a shortcut; shift alone types the digits of some keyboards
                !pointer || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed || step != 0 && event.isShiftPressed -> return@onPreviewKeyEvent false
                // once it is let go, as the row would take the release for a click
                aimed > 0 && (event.key == Key.Enter || event.key == Key.NumPadEnter) -> if (event.type == KeyEventType.KeyUp) set(aimed)
                event.type != KeyEventType.KeyDown -> return@onPreviewKeyEvent false
                step != 0 -> aimed = (shown + step).coerceIn(1, STARS)
                digit in 0..STARS -> set(digit)
                else -> return@onPreviewKeyEvent false
            }
            true
        }),
    )
}

// the stars to go under an album's name, only for a match that is saved; null while it isn't rated
@Composable
internal fun albumStars(album: RatingSubject?, artworkUrl: String): (@Composable (centered: Boolean) -> Unit)? {
    val open = LocalRate.current ?: return null
    val ratings = LocalSongRatings.current ?: return null
    val target by remember(ratings, album) { derivedStateOf { album?.let(ratings::known) } }
    val rated = target.takeIf { ratings.takesStars() }
    val stars = ratings.starsOf(rated)
    if (stars == 0) return null
    return { centered -> AlbumStars(stars, centered) { open(RateRequest(null, album, artworkUrl)) } }
}

// what has no stars and a login has asked the website about, for ten minutes as it may not have answered
private object Unrated {
    private var login: RatingAccounts? = null
    private val asked = HashMap<String, Long>()

    // every sign-in makes a new one, also when it is the same person
    fun has(login: RatingAccounts, target: RatingTarget) = this.login === login && asked[target.mbid]?.let { System.nanoTime() - it < 600_000_000_000 } == true

    fun add(login: RatingAccounts, target: RatingTarget) {
        if (this.login !== login) asked.clear()
        this.login = login
        asked[target.mbid] = System.nanoTime()
    }
}

@Composable
private fun AlbumStars(stars: Int, centered: Boolean, onClick: () -> Unit) {
    val yours = appString(R.string.rate_menu_yours, stars)
    val colors = MaterialTheme.colorScheme
    // these two lie on the cover's own colour, where the accent alone is too faint
    val ink = if (look() == PageLayout.SPOTLIGHT || look() == PageLayout.CONSOLE) lerp(colors.primary, colors.onSurface, 0.25f) else colors.primary
    Row(
        // the first star lines up with the text above it
        Modifier.offset(x = if (centered) 0.dp else (-8).dp).paperClip(MaterialTheme.shapes.small)
            .clickable(onClickLabel = appString(R.string.rate_menu_rate), role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand)
            .semantics { contentDescription = yours }.heightIn(min = if (STARS_BY_POINTER) 32.dp else 48.dp).padding(horizontal = 8.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Stars(stars, 20.dp, ink = ink)
        Count(stars, Modifier.clearAndSetSemantics {})
    }
}

@Composable
private fun Count(stars: Int, modifier: Modifier = Modifier) =
    Text("$stars", modifier, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)

@Composable
private fun Stars(lit: Int, cell: Dp, modifier: Modifier = Modifier, ink: Color = MaterialTheme.colorScheme.primary) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    repeat(STARS) { i ->
        Box(Modifier.width(cell), Alignment.Center) {
            Icon(if (i < lit) Icons.Filled.Star else Icons.Filled.StarBorder, null, Modifier.size(20.dp), if (i < lit) ink else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
        }
    }
}

// love and hate alone take no stars
@Composable
internal fun SongRatings.takesStars() = accounts.collectAsState().value.musicBrainz != null

@Composable
private fun SongRatings.starsOf(target: RatingTarget?, askAfterMs: Long = 0): Int {
    val stars = remember(this, target) { if (target == null) flowOf(0) else state(target).map { it.stars }.distinctUntilChanged() }.atOnce()
    // a new login knows only what is on the website
    LaunchedEffect(this, target, stars == 0) {
        val login = accounts.value
        if (target == null || stars > 0 || login.musicBrainzRefused || Unrated.has(login, target)) return@LaunchedEffect
        delay(askAfterMs)
        refresh(target)
        Unrated.add(login, target)
    }
    return stars
}

// read at once from memory, so nothing is laid out without its stars first
@Composable
internal fun <T> Flow<T>.atOnce(): T {
    var now by remember(this) { mutableStateOf(runBlocking { first() }) }
    LaunchedEffect(this) { collect { now = it } }
    return now
}

package com.aurora.music.ui.rating

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.HeartBroken
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.CommunityRating
import com.aurora.music.data.PageLayout
import com.aurora.music.data.RatingAccounts
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingState
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SongRatings
import com.aurora.music.data.ThemeStyle
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.PickerBack
import com.aurora.music.ui.components.PlaylistPickerFrame
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.explore.bigText
import com.aurora.music.ui.screens.settings.SegmentedChoice
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.OutlinedButton
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.block
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.likePop
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.screenEnter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

enum class RatingService { MUSICBRAINZ, LISTENBRAINZ }

// as long as windows waits for a second click
private const val DOUBLE_CLICK_MS = 500L

// most ratings are there sooner, which is nothing to wait for
private const val LATE_MS = 2_500L

// goes around the whole app; [onConnect] opens the page where that service is signed in, [average] shows what others gave
@Composable
fun RateHost(ratings: SongRatings?, onConnect: (RatingService) -> Unit, average: Boolean = true, content: @Composable () -> Unit) {
    val accounts by remember(ratings) { ratings?.accounts ?: MutableStateFlow(RatingAccounts()) }.collectAsState()
    // android builds the screen anew when a phone is folded or the language changes
    var open by rememberSaveable(stateSaver = RateRequest.Saved) { mutableStateOf(null) }
    val rate = remember { { request: RateRequest -> open = request } }
    // or it would come back by itself with the next login
    LaunchedEffect(accounts.any) { if (!accounts.any) open = null }
    CompositionLocalProvider(LocalSongRatings provides ratings, LocalRate provides rate.takeIf { accounts.any }) {
        content()
        val request = open
        if (ratings != null && request != null && accounts.any) PartLook(AppPart.OTHER) {
            PlaylistPickerFrame(busy = false, onDismiss = { open = null }) { RateSheet(ratings, accounts, request, average) { open = null; onConnect(it) } }
        }
    }
}

@Composable
internal fun ColumnScope.RateSheet(ratings: SongRatings, accounts: RatingAccounts, request: RateRequest, average: Boolean = true, onConnect: (RatingService) -> Unit) {
    // listenbrainz only knows songs
    val both = request.song != null && request.album != null && accounts.musicBrainz != null
    var turned by rememberSaveable(request) { mutableStateOf(false) }
    val album = if (both) turned else request.song == null
    val subject = (if (album) request.album else request.song) ?: return
    val matches = remember(request) {
        mutableStateMapOf<RatingKind, RatingMatch>().apply {
            listOfNotNull(request.song, request.album).forEach { one ->
                ratings.known(one)?.let { put(one.kind, RatingMatch.Found(it)) }
                if (ratings.isMissing(one)) put(one.kind, RatingMatch.Missing)
            }
        }
    }
    val match = matches[subject.kind]
    LaunchedEffect(subject, match == null) { if (match == null) matches[subject.kind] = ratings.find(subject) }
    // the picker over what was found, true once it asks for a name
    var picking by rememberSaveable(subject) { mutableStateOf<Boolean?>(null) }
    val options = (match as? RatingMatch.Unclear)?.options
    val choosing = picking != null || options != null
    val target = (match as? RatingMatch.Found)?.target
    val state = target?.let { remember(it) { ratings.state(it) }.atOnce() } ?: RatingState()
    var read by remember(target) { mutableStateOf(false) }
    // the stars and the feeling each version had before it got others here, null where it didn't
    val before = rememberSaveable(request) { HashMap<String, Pair<Int?, Int?>>() }
    // a new login can tell more
    LaunchedEffect(target, accounts.musicBrainz, accounts.listenBrainz) {
        if (target == null) return@LaunchedEffect
        ratings.refresh(target)
        read = true
        // musicbrainz put it together with another one meanwhile
        ratings.known(subject)?.takeIf { it.mbid != target.mbid }?.let { now ->
            before.remove(target.mbid)?.let { before[now.mbid] = it }
            matches[subject.kind] = RatingMatch.Found(now)
        }
    }
    val rate = { stars: Int -> if (target != null && stars != state.stars) { before[target.mbid] = before[target.mbid].let { (it?.first ?: state.stars) to it?.second }; ratings.rate(target, stars) } }
    val feel = { feeling: Int -> if (target != null) { before[target.mbid] = before[target.mbid].let { it?.first to (it?.second ?: state.feeling) }; ratings.feel(target, feeling) } }
    val lists = remember(request) { HashMap<Pair<RatingKind, String>, List<RatingTarget>>() }

    PickerBack(picking != null) { picking = null }
    // before a field takes it, which only lets go of the cursor then
    val back = Modifier.onPreviewKeyEvent { (picking != null && it.key == Key.Back).also { mine -> if (mine && it.type == KeyEventType.KeyUp) picking = null } }

    // a button that goes away takes the focus with it, and the keys need it
    val focus = remember { FocusRequester() }
    var inside by remember { mutableStateOf(false) }
    LaunchedEffect(inside) { if (!inside) focus.requestFocus() }
    val keys = back.then(if (choosing || accounts.musicBrainz == null) Modifier else Modifier.ratingKeys(rate))
    val pane = if (choosing) subject to picking else null
    // the second click of a double click must not land on what took the place of the first, also when that was the menu
    val place = listOf(album, picking, match.takeIf { target == null })
    var ready by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(place) { delay(DOUBLE_CLICK_MS); ready = place }
    val calm = Modifier.pointerInput(place) { awaitPointerEventScope { while (true) { val event = awaitPointerEvent(PointerEventPass.Initial); if (ready != place) event.changes.forEach { it.consume() } } } }
    Column(Modifier.weight(1f, fill = false).bleed().then(calm).then(keys).onFocusChanged { inside = it.hasFocus }.focusRequester(focus).focusTarget()
        .verticalScroll(key(pane) { rememberScrollState() }).animateContentSize(Motion.enter()).screenEnter(pane).padding(start = Bleed, end = Bleed, bottom = 24.dp)) {
        if (choosing) key(pane) {
            // what was given here was meant for the right version, which goes last as both can be one song by now
            fun leave(next: RatingTarget?) {
                if (target != null && next?.mbid != target.mbid) before.remove(target.mbid)?.let { (stars, feeling) ->
                    // null when there is nothing to move, or else what [next] had
                    fun move(had: Int?, given: Int, of: (RatingState) -> Int, give: (RatingTarget, Int) -> Unit): Int? {
                        if (had == null || given == 0) return null
                        give(target, had)
                        return next?.let { version -> of(runBlocking { ratings.state(version).first() }).also { give(version, given) } }
                    }
                    val had = move(stars, state.stars, RatingState::stars, ratings::rate) to move(feeling, state.feeling, RatingState::feeling, ratings::feel)
                    if (next != null) before[next.mbid] = had
                }
                matches[subject.kind] = if (next != null) RatingMatch.Found(next) else RatingMatch.Missing
                picking = null
            }
            VersionPicker(ratings, subject, request.artworkUrl, options.takeIf { picking == null }, target, typing = picking == true, lists, onBack = { picking = null }.takeIf { picking != null },
                onSearch = { picking = true }, onNone = { ratings.chooseNone(subject); leave(null) }, kinds = { if (both && picking == null) KindSwitch(album) { turned = it } }) {
                ratings.choose(subject, it)
                leave(it)
            }
        } else {
            SheetHead(subject.title, subject.artist) { Artwork(request.artworkUrl, MaterialTheme.colorScheme.primary, Modifier.size(64.dp), corner = 10.dp) }
            if (both) KindSwitch(album) { turned = it }
            when (match) {
                RatingMatch.Missing -> {
                    RateCard(appString(R.string.rating_missing), appString(if (album) R.string.rating_missing_album else if (accounts.musicBrainz == null) R.string.rating_missing_feeling else R.string.rating_missing_song), top = 20.dp, spoken = true)
                    SheetActions(appString(R.string.rating_search) to { picking = true })
                }
                RatingMatch.Unreachable -> Unreachable { matches.remove(subject.kind) }
                else -> Rating(accounts, subject, target, state, average, looking = !read, rate, feel, onChange = { picking = false }, onConnect)
            }
        }
    }
}

// [target] is null while it is looked up, with everything in the place it will have
@Composable
private fun ColumnScope.Rating(accounts: RatingAccounts, subject: RatingSubject, target: RatingTarget?, state: RatingState, average: Boolean, looking: Boolean, onRate: (Int) -> Unit, onFeel: (Int) -> Unit, onChange: () -> Unit, onConnect: (RatingService) -> Unit) {
    val stars = accounts.musicBrainz != null
    val dim by animateFloatAsState(if (target == null) 0.4f else 1f, Motion.state(), label = "looking")
    if (stars) {
        RatingStars(state.stars, onRate, Modifier.padding(top = 20.dp).align(Alignment.CenterHorizontally).alpha(dim), enabled = target != null)
        val refused = accounts.musicBrainzRefused
        // a new one on its way doesn't take back that the last one was saved
        val saved = remember(target) { booleanArrayOf(false) }
        if (!state.starsWaiting) saved[0] = state.stars > 0
        val (icon, said) = when {
            target == null -> null to R.string.rating_looking
            refused -> Icons.Filled.ErrorOutline to R.string.rating_refused
            isLate(state.starsWaiting, target) -> Icons.Filled.Schedule to R.string.rating_waiting
            state.stars > 0 && saved[0] -> Icons.Filled.CheckCircle to R.string.rating_saved
            state.stars == 0 && state.starsTurnedDown -> Icons.Filled.ErrorOutline to R.string.copy_error_declined
            else -> null to R.string.rating_hint
        }
        val again = appString(R.string.rating_connect_again)
        val remove = appString(R.string.rating_remove)
        val actions = listOfNotNull((again to { onConnect(RatingService.MUSICBRAINZ) }).takeIf { refused }, (remove to { onRate(0) }).takeIf { state.stars > 0 })
        // room for the longest it gets, so a tap that is on its way still meets the star
        val longest = if (refused) appString(R.string.rating_refused) else listOf(appString(R.string.rating_waiting), appString(R.string.rating_saved)).maxBy { it.length }
        Box(Modifier.fillMaxWidth()) {
            StatusLine(Icons.Filled.CheckCircle, longest, listOfNotNull(again.takeIf { refused }, remove).map { it to null }, Modifier.alpha(0f).clearAndSetSemantics {})
            StatusLine(icon, appString(said, "MusicBrainz"), if (target == null) emptyList() else actions, Modifier.screenEnter(said), alarming = icon == Icons.Filled.ErrorOutline)
        }
    }
    if (accounts.listenBrainz != null && subject.kind == RatingKind.SONG) {
        val loved = state.feeling > 0
        val hated = state.feeling < 0
        val place = Modifier.fillMaxWidth().padding(top = if (stars) 8.dp else 20.dp).alpha(dim)
        val buttons = @Composable { each: Modifier ->
            Feeling(appString(R.string.rating_love), if (loved) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, loved, target != null, each) { onFeel(if (loved) 0 else 1) }
            Feeling(appString(R.string.rating_hate), Icons.Filled.HeartBroken, hated, target != null, each) { onFeel(if (hated) 0 else -1) }
        }
        if (bigText()) Column(place, Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) } else Row(place, Arrangement.spacedBy(12.dp)) { buttons(Modifier.weight(1f)) }
        val refused = accounts.listenBrainzRefused
        val late = isLate(state.feelingWaiting, target)
        val declined = state.feeling == 0 && state.feelingTurnedDown
        if (!stars || refused || late || declined) {
            val (icon, said) = when {
                refused -> Icons.Filled.ErrorOutline to R.string.rating_feeling_refused
                target == null -> null to R.string.rating_looking
                late -> Icons.Filled.Schedule to R.string.rating_feeling_waiting
                state.feelingWaiting -> null to R.string.rating_feeling_hint
                loved -> Icons.Filled.CheckCircle to R.string.rating_loved
                hated -> Icons.Filled.CheckCircle to R.string.rating_hated
                declined -> Icons.Filled.ErrorOutline to R.string.copy_error_declined
                else -> null to R.string.rating_feeling_hint
            }
            StatusLine(icon, appString(said, "ListenBrainz"), if (refused) listOf(appString(R.string.rating_connect_again) to { onConnect(RatingService.LISTENBRAINZ) }) else emptyList(), Modifier.screenEnter(said), alarming = icon == Icons.Filled.ErrorOutline)
        }
    }
    RateCard(target?.title, target?.line(subject.artist), eyebrow = appString(R.string.rating_found_as), label = appString(R.string.rating_change), onClick = onChange.takeIf { target != null })
    if (!stars) RateCard(appString(R.string.musicbrainz_connect), appString(R.string.musicbrainz_summary)) { onConnect(RatingService.MUSICBRAINZ) }
    else if (average) Community(state.community, looking)
}

// true for one that takes long, or that waited before the sheet was open
@Composable
private fun isLate(waiting: Boolean, target: RatingTarget?): Boolean {
    var late by remember(target) { mutableStateOf(waiting) }
    LaunchedEffect(target, waiting) { if (!waiting) late = false else if (!late) { delay(LATE_MS); late = true } }
    return waiting && late
}

@Composable
internal fun SheetHead(title: String, detail: String, gap: Dp = 16.dp, spoken: Boolean = false, lead: @Composable () -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = if (bigText()) Alignment.Top else Alignment.CenterVertically) {
    lead()
    Column(Modifier.weight(1f).padding(start = gap), Arrangement.spacedBy(2.dp)) {
        val lines = if (bigText()) 4 else 2
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading(); if (spoken) liveRegion = LiveRegionMode.Polite })
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun KindSwitch(album: Boolean, onPick: (Boolean) -> Unit) {
    val names = listOf(appString(R.string.text_song_bd1189), appString(R.string.text_album_dfb4c9))
    val outer = Modifier.padding(top = 20.dp)
    if (!isClassicLook() || LocalUiPrefs.current.themeStyle == ThemeStyle.GLASS) return SegmentedChoice(names, if (album) 1 else 0, outer) { onPick(it == 1) }
    val colors = MaterialTheme.colorScheme
    val at by animateFloatAsState(if (album) 1f else 0f, Motion.enter(), label = "kind")
    val shape = MaterialTheme.shapes.small
    Row(outer.fillMaxWidth().selectableGroup().clip(MaterialTheme.shapes.medium).background(colors.surfaceContainerHigh).padding(4.dp).drawBehind {
        val half = size.width / 2
        translate(half * if (layoutDirection == LayoutDirection.Rtl) 1f - at else at) { drawOutline(shape.createOutline(Size(half, size.height), layoutDirection, this), colors.inverseSurface) }
    }) {
        names.forEachIndexed { i, name ->
            val on = album == (i == 1)
            // a press and the focus are drawn in it too, and the usual colour can't be seen on the picked half
            CompositionLocalProvider(LocalContentColor provides lerp(colors.onSurfaceVariant, colors.inverseOnSurface, if (i == 1) at else 1f - at)) {
                Box(Modifier.weight(1f).clip(shape).selectable(on, role = Role.Tab) { onPick(i == 1) }.pointerHoverIcon(PointerIcon.Hand).heightIn(min = 48.dp).padding(horizontal = 8.dp), Alignment.Center) {
                    Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// what became of the rating, read out when it changes
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusLine(icon: ImageVector?, text: String, actions: List<Pair<String, (() -> Unit)?>>, modifier: Modifier, alarming: Boolean = false) = FlowRow(modifier.fillMaxWidth(), Arrangement.Center) {
    val color = if (alarming) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null && !bigText()) Icon(icon, null, Modifier.padding(end = 8.dp).size(20.dp), tint = color)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, textAlign = TextAlign.Center)
    }
    actions.forEach { (name, onClick) -> SheetAction(name, onClick) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SheetActions(vararg actions: Pair<String, () -> Unit>) =
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.Center) { actions.forEach { (name, onClick) -> SheetAction(name, onClick) } }

@Composable
private fun SheetAction(name: String, onClick: (() -> Unit)?) =
    TextButton(onClick ?: {}, Modifier.heightIn(min = 48.dp), enabled = onClick != null, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(name, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }

@Composable
private fun Feeling(name: String, icon: ImageVector, on: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val framed = !isPaperTheme() && (isClassicLook() || look() == PageLayout.CONSOLE)
    val line = if (on) BorderStroke(2.dp, colors.primary) else if (framed) BorderStroke(1.dp, colors.onSurfaceVariant.copy(alpha = 0.75f)) else null
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp).semantics { selected = on }, enabled, if (isClassicLook()) MaterialTheme.shapes.medium else ButtonDefaults.outlinedShape, border = line, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        Icon(icon, null, Modifier.size(20.dp).likePop(on, Unit), tint = if (on) colors.primary else colors.onSurface)
        Text(name, Modifier.padding(start = 8.dp), color = colors.onSurface, style = MaterialTheme.typography.titleSmall, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// without a [title] it is only the place the card will take
@Composable
internal fun RateCard(title: String?, detail: String?, eyebrow: String? = null, top: Dp = 12.dp, label: String? = null, spoken: Boolean = false, onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val press = if (onClick == null) Modifier else Modifier.clickable(onClickLabel = label, role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand)
    Row(Modifier.padding(top = top).fillMaxWidth().block(MaterialTheme.shapes.medium, edge = 0.dp, vertical = 14.dp, press = press), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).then(if (spoken) Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite } else Modifier), Arrangement.spacedBy(2.dp)) {
            if (eyebrow != null) Line(eyebrow.takeIf { title != null }, type.bodyMedium, colors.onSurfaceVariant, 148.dp)
            Line(title, type.titleMedium.copy(fontWeight = FontWeight.SemiBold), colors.onSurface, 104.dp)
            if (detail != "") Line(detail, type.bodyMedium, colors.onSurfaceVariant, 200.dp)
        }
        if (onClick != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.padding(start = 12.dp), tint = colors.onSurface)
    }
}

// a bar of [width] and one line high until there is a text
@Composable
internal fun Line(text: String?, style: TextStyle, color: Color, width: Dp) {
    if (text != null) Text(text, style = style, color = color, overflow = TextOverflow.Ellipsis, maxLines = 4)
    else Box(Modifier.width(width).bar()) { Text("", style = style) }
}

// a screen reader has nothing to stop for here
@Composable
private fun Modifier.bar(): Modifier {
    val color = MaterialTheme.colorScheme.onSurface
    val square = isPaperTheme()
    // it breathes, as an answer can take many seconds
    val alpha by rememberInfiniteTransition(label = "searching").animateFloat(0.1f, 0.2f, infiniteRepeatable(tween(900, easing = Motion.EaseInOut), RepeatMode.Reverse), label = "searching")
    return clearAndSetSemantics {}.drawBehind {
        val high = size.height * 0.7f
        drawRoundRect(color, Offset(0f, (size.height - high) / 2), Size(size.width, high), CornerRadius(if (square) 0f else high / 2), alpha = alpha)
    }
}

@Composable
internal fun Unreachable(onRetry: () -> Unit) {
    RateCard(appString(R.string.rating_unreachable), appString(R.string.rating_unreachable_hint), top = 20.dp, spoken = true)
    SheetActions(appString(R.string.text_try_again_042c86) to onRetry)
}

private val Decimal = Regex("""\p{Nd}+\p{P}\p{Nd}+""")

// hidden without votes, but it keeps its place so the stars don't move under a finger
@Composable
private fun ColumnScope.Community(rating: CommunityRating?, looking: Boolean) {
    val shown = rating?.takeIf { it.votes > 0 }
    val place = Modifier.padding(top = 16.dp).align(Alignment.CenterHorizontally)
    Average(shown ?: CommunityRating(3.9f, 10), when { shown != null -> place; looking -> place.bar().alpha(0f); else -> place.clearAndSetSemantics {}.alpha(0f) })
}

@Composable
private fun Average(rating: CommunityRating, modifier: Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    val colors = MaterialTheme.colorScheme
    val text = appString(R.string.rating_average, rating.average, appPlural(R.plurals.rating_count, rating.votes))
    if (!bigText()) Icon(Icons.Filled.Group, null, Modifier.padding(end = 8.dp).size(20.dp), tint = colors.onSurfaceVariant)
    Text(buildAnnotatedString {
        append(text)
        Decimal.find(text)?.let { addStyle(SpanStyle(color = colors.onSurface, fontWeight = FontWeight.SemiBold), it.range.first, it.range.last + 1) }
    }, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
}

// a dot at the end of a line looks lost, and large text wraps
@Composable
internal fun joined(vararg parts: String?): String = parts.filterNot { it.isNullOrBlank() }.joinToString(if (bigText()) ", " else " · ")

@Composable
private fun RatingTarget.line(wanted: String): String = if (kind == RatingKind.ALBUM) joined(artist, year.takeIf { it > 0 }?.toString()) else joined(artist.takeUnless { it.equals(wanted, true) }, album, year.takeIf { it > 0 }?.toString(), lengthSec.takeIf { it > 0 }?.let(::formatTime))

private val Bleed = 8.dp

// lets a press reach past the text on both sides
internal fun Modifier.bleed(): Modifier = layout { measurable, limits ->
    val more = Bleed.roundToPx()
    val placed = measurable.measure(limits.copy(minWidth = limits.maxWidth + more * 2, maxWidth = limits.maxWidth + more * 2))
    layout(limits.maxWidth, placed.height) { placed.place(-more, 0) }
}

package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.RatingAccounts
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingState
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SongRatings
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.ratingSubject
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.collection.CollectionMenu
import com.aurora.music.ui.collection.WithMenus
import com.aurora.music.ui.collection.asCollection
import com.aurora.music.ui.components.SongRow
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.player.PlayerFixtures
import com.aurora.music.ui.playlist.LocalSelectionController
import com.aurora.music.ui.playlist.LocalSongSelecting
import com.aurora.music.ui.playlist.SelectionActions
import com.aurora.music.ui.playlist.SelectionController
import com.aurora.music.ui.playlist.SongPicking
import com.aurora.music.ui.playlist.SongSelecting
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.ui.screens.player.PlayerScreen
import com.aurora.music.ui.shell.ShellPlayer
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.viewmodel.DetailUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

// keeps matches and stars in memory and writes down what it was asked for
internal class MenuRatings(vararg rated: Pair<RatingSubject, Int>, private val answer: suspend (RatingSubject) -> RatingMatch = { RatingMatch.Missing }) : SongRatings {
    override val accounts = MutableStateFlow(RatingAccounts(musicBrainz = "alex"))
    private val matches = ConcurrentHashMap(rated.associate { it.first.key to target(it.first) })
    private val states = ConcurrentHashMap(rated.associate { target(it.first).mbid to MutableStateFlow(RatingState(it.second)) })
    val looked = CopyOnWriteArrayList<String>()
    val stopped = CopyOnWriteArrayList<String>()
    val sent = CopyOnWriteArrayList<Pair<String, Int>>()

    override fun known(subject: RatingSubject) = matches[subject.key]
    override suspend fun find(subject: RatingSubject): RatingMatch {
        looked += subject.title
        val found = try { answer(subject) } catch (e: CancellationException) { stopped += subject.title; throw e }
        if (found is RatingMatch.Found) matches[subject.key] = found.target
        return found
    }
    override suspend fun search(kind: RatingKind, text: String) = error("a menu never searches")
    override fun choose(subject: RatingSubject, target: RatingTarget) { matches[subject.key] = target }
    override fun state(target: RatingTarget) = states.getOrPut(target.mbid) { MutableStateFlow(RatingState()) }
    override suspend fun refresh(target: RatingTarget) = error("a menu never refreshes")
    override fun rate(target: RatingTarget, stars: Int) { sent += target.title to stars; state(target).value = RatingState(stars) }
    override fun feel(target: RatingTarget, feeling: Int) = error("a menu has no love or hate")

    companion object {
        fun target(subject: RatingSubject) = RatingTarget(subject.kind, "id-${subject.key}", subject.title, subject.artist)
    }
}

@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class RateMenuTest {
    private val song = Samples.songs[0]
    private val rate = appString(R.string.rate_menu_rate)
    private val opened = mutableListOf<RateRequest>()
    private val found: suspend (RatingSubject) -> RatingMatch = { RatingMatch.Found(MenuRatings.target(it)) }

    private fun screen(ratings: SongRatings, connected: Boolean = true, prefs: UiPrefs = UiPrefs(), width: Float = 1180f, content: @Composable () -> Unit, test: ComposeUiTest.() -> Unit) =
        AccountEnvironment().use { environment ->
            runSkikoComposeUiTest(size = Size(width, 900f)) {
                setContent {
                    environment.Content(prefs) {
                        CompositionLocalProvider(LocalSongRatings provides ratings, LocalRate provides if (connected) ({ opened += it }) else null) { WithMenus { content() } }
                    }
                }
                test()
            }
        }

    private fun songs(ratings: SongRatings, vararg songs: Song = arrayOf(song), connected: Boolean = true, test: ComposeUiTest.() -> Unit) =
        screen(ratings, connected, content = { Column { songs.forEach { SongRow(it, false, false, onClick = {}, onToggleLike = {}) } } }, test = test)

    private fun ComposeUiTest.menu(title: String = song.title) {
        onNodeWithText(title).performMouseInput { rightClick() }
        waitForIdle()
    }

    private fun ComposeUiTest.row() = onAllNodesWithText(rate).onLast()
    // the stars sit at the end of the row, 26 dp each and 12 dp from its edge
    private fun ComposeUiTest.star(n: Int) = row().performMouseInput { click(Offset(width - 12f - (5 - n) * 26f - 13f, height / 2f)) }
    private fun ComposeUiTest.press(key: Key, char: Int = 0) {
        listOf(KeyEventType.KeyDown, KeyEventType.KeyUp).forEach { onAllNodes(isRoot()).onLast().performKeyPress(KeyEvent(key, it, codePoint = char)) }
        waitForIdle()
    }

    @Test fun onlySongsCanBeRatedAndOnlyWhileConnected() {
        val others = listOf(song.copy(id = "radio:1", title = "Station"), song.copy(id = "podcast:1", title = "Episode"), song.copy(id = "aurora-mix:1", title = "Mix"),
            song.copy(id = "book", title = "Chapter", spokenPart = SpokenPart("book")), song.copy(id = "nobody", title = "Nobody", artist = ""))
        others.forEach { other -> songs(MenuRatings(), other) { menu(other.title); onNodeWithText(appString(R.string.text_play_5d12bd)).assertExists(); onAllNodesWithText(rate).assertCountEquals(0) } }
        val unasked = MenuRatings()
        songs(unasked, connected = false) { menu(); onAllNodesWithText(rate).assertCountEquals(0) }
        assertEquals(emptyList<String>(), unasked.looked)
        songs(MenuRatings()) { menu(); row().assertExists() }
        // twenty minutes or half a minute long, it is still a song
        listOf(1_400, 30).forEach { long -> songs(MenuRatings(), song.copy(durationSec = long)) { menu(); row().assertExists() } }
    }

    @Test fun severalPickedSongsHaveNoRate() {
        val controller = SelectionController(SongSelecting(), SelectionActions(playNext = {}, addToQueue = {}, editor = { null }, message = {}, offers = emptyList()))
        screen(MenuRatings(), content = {
            CompositionLocalProvider(LocalSongSelecting provides controller.selecting, LocalSelectionController provides controller) {
                val songs = Samples.songs.take(3)
                SongPicking(songs, "list", null) { Column { songs.forEach { SongRow(it, false, false, onClick = {}, onToggleLike = {}) } } }
            }
        }) {
            menu()
            onNodeWithText(appString(R.string.selection_start)).performClick()
            menu()
            onNodeWithText(appString(R.string.insights_clear_selection)).assertExists()
            onAllNodesWithText(rate).assertCountEquals(0)
        }
    }

    @Test fun oneClickOnAStarRatesAKnownSong() {
        val ratings = MenuRatings(song.ratingSubject() to 2)
        songs(ratings) {
            menu()
            row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 2)))
            star(4)
            waitForIdle()
            onAllNodesWithText(rate).assertCountEquals(0)
            assertEquals(listOf(song.title to 4), ratings.sent)
            assertEquals("the dialog stays away", emptyList<RateRequest>(), opened)
            assertEquals("a saved match needs no lookup", emptyList<String>(), ratings.looked)
            menu()
            row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 4)))
            row().performMouseInput { click(Offset(60f, height / 2f)) }
            assertEquals(listOf(song.ratingSubject()), opened.map { it.song })
        }
    }

    @Test fun aSongFoundWhileTheMenuIsOpenTakesAClickToo() {
        val ratings = MenuRatings(answer = found)
        songs(ratings) {
            menu()
            star(5)
            assertEquals(listOf(song.title), ratings.looked)
            assertEquals(listOf(song.title to 5), ratings.sent)
        }
    }

    @Test fun anUnknownSongOpensTheDialogWhereverTheRowIsClicked() {
        listOf(RatingMatch.Missing, RatingMatch.Unreachable, RatingMatch.Unclear(listOf(MenuRatings.target(song.ratingSubject())))).forEach { answer ->
            val ratings = MenuRatings { answer }
            opened.clear()
            songs(ratings) {
                menu()
                star(4)
                waitForIdle()
                assertEquals(listOf(RateRequest(song.ratingSubject(), RatingSubject(RatingKind.ALBUM, song.album, song.artist), song.artworkUrl)), opened)
                assertEquals(emptyList<Pair<String, Int>>(), ratings.sent)
            }
        }
    }

    @Test fun theLookupRunsOnceAndEndsWithTheMenu() {
        val ratings = MenuRatings { awaitCancellation() }
        songs(ratings) {
            assertEquals("a list alone asks for nothing", emptyList<String>(), ratings.looked)
            menu()
            row().performMouseInput { moveTo(Offset(20f, 20f)); moveTo(Offset(width - 40f, 20f)) }
            waitForIdle()
            assertEquals(listOf(song.title), ratings.looked)
            assertEquals(emptyList<String>(), ratings.stopped)
            press(Key.Escape)
            waitUntil(timeoutMillis = 5_000) { ratings.stopped.isNotEmpty() }
            assertEquals(listOf(song.title), ratings.looked)
        }
    }

    @Test fun keysRateToo() {
        val ratings = MenuRatings(song.ratingSubject() to 2)
        songs(ratings) {
            fun focused() { menu(); while (runCatching { row().assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)) }.isFailure) press(Key.DirectionDown) }
            focused(); press(Key.Three, '3'.code)
            focused(); press(Key.DirectionRight); press(Key.DirectionRight); press(Key.Enter)
            focused(); press(Key.DirectionLeft); press(Key.Enter)
            focused(); press(Key.Zero, '0'.code)
            assertEquals(listOf(3, 5, 4, 0), ratings.sent.map { it.second })
            assertEquals(emptyList<RateRequest>(), opened)
            focused(); press(Key.Enter)
            assertEquals("without a star picked enter opens the dialog", 1, opened.size)
        }
    }

    @Test fun rightToLeftCountsFromTheRight() {
        val ratings = MenuRatings(song.ratingSubject() to 1)
        screen(ratings, content = { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { SongRow(song, false, false, onClick = {}, onToggleLike = {}) } }) {
            menu()
            row().performMouseInput { click(Offset(12f + 13f, height / 2f)) }
            assertEquals(listOf(song.title to 5), ratings.sent)
        }
    }

    @Test fun aLongWordForRateStaysWholeBesideTheStars() =
        screen(MenuRatings(song.ratingSubject() to 1), content = { CompositionLocalProvider(LocalDensity provides Density(1f, 5f)) { SongRow(song, false, false, onClick = {}, onToggleLike = {}) } }) {
            menu()
            val laid = mutableListOf<TextLayoutResult>()
            onAllNodesWithText(rate, useUnmergedTree = true).onLast().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(laid) }
            assertEquals(1, laid.single().lineCount)
        }

    @Test fun aScreenReaderGetsOneSliderInTheMenu() {
        val ratings = MenuRatings(song.ratingSubject() to 4)
        songs(ratings) {
            menu()
            row().assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(4f, 0f..5f, 4)))
                .performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
            waitForIdle()
            row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 3)))
            assertEquals(listOf(song.title to 3), ratings.sent)
        }
    }

    @Test fun loveAndHateAloneShowNoStars() {
        val ratings = MenuRatings(song.ratingSubject() to 4).apply { accounts.value = RatingAccounts(listenBrainz = "alex") }
        songs(ratings) {
            menu()
            row().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo)).performClick()
            assertEquals(1, opened.size)
        }
    }

    @Test fun aPhoneShowsTheCountAndOpensTheSheet() {
        val request = RateRequest(song.ratingSubject(), null)
        fun phone(ratings: MenuRatings, test: ComposeUiTest.() -> Unit) = screen(ratings, content = { Column(Modifier.width(260.dp)) { RateMenuItem(request, {}, pointer = false) } }, test = test)
        val ratings = MenuRatings(song.ratingSubject() to 4)
        phone(ratings) {
            row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 4))).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
            star(1)
            assertEquals(listOf(request), opened)
            assertEquals(emptyList<Pair<String, Int>>(), ratings.sent)
        }
        phone(MenuRatings(song.ratingSubject() to 0)) { row().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription)) }
    }

    @Test fun theAlbumMenuRatesAlbumsOnly() {
        val album = Samples.albums[1]
        fun menuOf(item: CollectionItem, ratings: MenuRatings = MenuRatings(answer = found), test: ComposeUiTest.() -> Unit) =
            screen(ratings, content = { CollectionMenu(item, expanded = true) {} }) { waitForIdle(); test() }
        val ratings = MenuRatings(answer = found)
        menuOf(album.asCollection(), ratings) {
            star(3)
            assertEquals(listOf(album.title), ratings.looked)
            assertEquals(listOf(album.title to 3), ratings.sent)
            row().performMouseInput { click(Offset(60f, height / 2f)) }
            assertEquals(listOf(RateRequest(null, album.ratingSubject(), album.artworkUrl)), opened)
        }
        listOf("playlist", "artist", "smart", "liked").forEach { kind -> menuOf(CollectionItem(kind, "x", "X")) { onAllNodesWithText(rate).assertCountEquals(0) } }
        // a pin keeps the words of the page, year and all
        val pinned = MenuRatings(album.ratingSubject() to 5)
        menuOf(CollectionItem("album", album.id, album.title, "${album.artist} • 2023"), pinned) { row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 5))) }
    }

    @Composable
    private fun Page(data: com.aurora.music.data.DetailData = Samples.albumDetail, kind: String = "album") = DetailScreen(
        contentPadding = PaddingValues(), state = DetailUiState(loading = false, data = data), likedIds = emptySet(), currentSongId = "", isPlaying = false,
        onBack = {}, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> },
        itemKind = kind, isItemLiked = false, onToggleItemLike = {}, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {},
        onDownloadAll = {}, onRemoveDownloads = {}, collectionKey = "$kind:a0",
    )

    private val album = Samples.albums[0].ratingSubject()
    private fun yours(stars: Int) = appString(R.string.rate_menu_yours, stars)

    @Test fun theAlbumPageShowsTheStarsInEveryLayoutWithoutAskingForThem() {
        for (layout in listOf(PageLayout.CLASSIC, PageLayout.SPOTLIGHT, PageLayout.CONSOLE, PageLayout.DRIFT, PageLayout.COVER)) for (width in listOf(420f, 1180f)) {
            val ratings = MenuRatings(album to 4)
            opened.clear()
            screen(ratings, prefs = UiPrefs(detailStyle = layout), width = width, content = { PartLook(AppPart.DETAIL) { Page() } }) {
                waitForIdle()
                onNodeWithContentDescription(yours(4)).performClick()
                assertEquals("layout $layout at $width", listOf(RateRequest(null, album, Samples.albumDetail.info.artUrl)), opened)
                assertEquals("layout $layout asked", emptyList<String>(), ratings.looked)
            }
        }
    }

    @Test fun theAlbumPageShowsNothingWithoutARating() {
        fun none(ratings: MenuRatings, connected: Boolean = true, content: @Composable () -> Unit = { Page() }) = screen(ratings, connected, content = content) {
            waitForIdle()
            (0..5).forEach { onAllNodesWithContentDescription(yours(it)).assertCountEquals(0) }
            assertEquals(emptyList<String>(), ratings.looked)
        }
        none(MenuRatings(answer = found))
        none(MenuRatings(album to 0))
        none(MenuRatings(album to 4), connected = false)
        none(MenuRatings(album to 4).apply { accounts.value = RatingAccounts(listenBrainz = "alex") })
        none(MenuRatings(album to 4)) { Page(kind = "playlist") }
        none(MenuRatings(album to 4)) { Page(Samples.albumDetail.copy(tracks = Samples.albumDetail.tracks.map { it.copy(spokenPart = SpokenPart("book")) })) }
    }

    @Test fun ratingAnAlbumFromItsMenuShowsOnThePageBehind() {
        val ratings = MenuRatings(answer = found)
        screen(LiveRatings(ratings), content = { Page() }) {
            onAllNodesWithContentDescription(appString(R.string.text_more_4bab2d)).onFirst().performClick()
            waitForIdle()
            star(4)
            waitForIdle()
            assertEquals(listOf(album.title to 4), ratings.sent)
            onNodeWithContentDescription(yours(4)).assertExists()
        }
    }

    @Test fun everyPlayerLayoutHasRateInItsMenuForSongsOnly() {
        listOf(PlayerStyle.CLASSIC, PlayerStyle.SPOTLIGHT, PlayerStyle.CONSOLE, PlayerStyle.DRIFT, PlayerStyle.COVER).forEach { style ->
            var state by mutableStateOf(PlayerFixtures.playing.copy(isPlaying = false))
            val ratings = MenuRatings(state.current.ratingSubject() to 3)
            screen(ratings, prefs = UiPrefs(playerStyle = style), width = 1440f, content = {
                CompositionLocalProvider(LocalPlayer provides ShellPlayer(state)) { PartLook(AppPart.PLAYER) {
                    PlayerScreen(state = state, onCollapse = {}, onTogglePlay = {}, onNext = {}, onPrevious = {}, onSeek = {}, onToggleLike = {}, onToggleShuffle = {}, onCycleRepeat = {},
                        onOpenSpeedPitch = {}, onGoToAlbum = {}, onGoToArtist = {}, onOpenOutput = {}, onOpenSleep = {}, onOpenVisualizer = {}, onOpenSignalPath = {}, onSonicRadio = {},
                        onAutoDj = {}, paneContent = { pane, _ -> Text("pane $pane") })
                } }
            }) {
                waitForIdle()
                assertEquals("the player itself has no stars", 0, onAllNodesWithContentDescription(yours(3)).fetchSemanticsNodes().size)
                assertEquals("style $style looked before its menu", emptyList<String>(), ratings.looked)
                onAllNodesWithContentDescription(appString(R.string.text_more_4bab2d)).onFirst().performClick()
                waitForIdle()
                row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 3)))
                state = state.copy(current = state.current.copy(id = "radio:1"))
                waitForIdle()
                assertTrue("style $style", onAllNodesWithText(rate).fetchSemanticsNodes().isEmpty())
            }
        }
    }
}

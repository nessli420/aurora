package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import com.aurora.music.data.DOWNLOADED_ALBUM
import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.DownloadRow
import com.aurora.music.data.DownloadedLibrary
import com.aurora.music.data.DownloadedSong
import com.aurora.music.data.HomeData
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PageLayout
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.RatingAccounts
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingState
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SongRatings
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.mergeNamespace
import com.aurora.music.data.ratingSubject
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.localization.appString
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.collection.CollectionMenu
import com.aurora.music.ui.collection.WithMenus
import com.aurora.music.ui.collection.asCollection
import com.aurora.music.ui.collection.ratingSubject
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
import com.aurora.music.ui.screens.home.asCollection
import com.aurora.music.ui.screens.home.heroesOf
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.ui.screens.library.albumRow
import com.aurora.music.ui.screens.player.PlayerScreen
import com.aurora.music.ui.shell.ShellPlayer
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.viewmodel.DetailUiState
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

// keeps matches and stars in memory and writes down what it was asked for
internal class MenuRatings(vararg rated: Pair<RatingSubject, Int>, private val answer: suspend (RatingSubject) -> RatingMatch = { RatingMatch.Missing }) : SongRatings {
    override val accounts = MutableStateFlow(RatingAccounts(musicBrainz = "alex"))
    private val matches = ConcurrentHashMap(rated.associate { it.first.key to target(it.first) })
    private val states = ConcurrentHashMap(rated.associate { target(it.first).mbid to MutableStateFlow(RatingState(it.second)) })
    val looked = CopyOnWriteArrayList<String>()
    val stopped = CopyOnWriteArrayList<String>()
    val sent = CopyOnWriteArrayList<Pair<String, Int>>()

    override fun known(subject: RatingSubject) = matches[subject.key]
    override fun isMissing(subject: RatingSubject) = false
    override suspend fun find(subject: RatingSubject): RatingMatch {
        looked += subject.title
        val found = try { answer(subject) } catch (e: CancellationException) { stopped += subject.title; throw e }
        if (found is RatingMatch.Found) matches[subject.key] = found.target
        return found
    }
    override suspend fun search(kind: RatingKind, text: String) = error("a menu never searches")
    override fun choose(subject: RatingSubject, target: RatingTarget) { matches[subject.key] = target }
    override fun chooseNone(subject: RatingSubject) { matches -= subject.key }
    override fun state(target: RatingTarget) = states.getOrPut(target.mbid) { MutableStateFlow(RatingState()) }
    // what the website has, by title
    val website = ConcurrentHashMap<String, Int>()
    val read = CopyOnWriteArrayList<String>()
    override suspend fun refresh(target: RatingTarget) { read += target.title; website[target.title]?.let { state(target).value = RatingState(it) } }
    override fun rate(target: RatingTarget, stars: Int) { sent += target.title to stars; state(target).value = RatingState(stars) }
    override fun feel(target: RatingTarget, feeling: Int) = error("a menu has no love or hate")

    companion object {
        fun target(subject: RatingSubject) = RatingTarget(subject.kind, "id-${subject.key}", subject.title, subject.artist)
    }
}

@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class RateMenuTest {
    @get:Rule val folder = TemporaryFolder()
    private val song = Samples.songs[0]
    private val rate = appString(R.string.rate_menu_rate)
    private val opened = mutableListOf<RateRequest>()
    private val found: suspend (RatingSubject) -> RatingMatch = { RatingMatch.Found(MenuRatings.target(it)) }

    private fun screen(ratings: SongRatings, connected: Boolean = true, prefs: UiPrefs = UiPrefs(), width: Float = 1180f, height: Float = 900f, repository: MusicRepository? = null, content: @Composable () -> Unit, test: ComposeUiTest.() -> Unit) =
        AccountEnvironment().use { environment ->
            runSkikoComposeUiTest(size = Size(width, height)) {
                setContent {
                    environment.Content(prefs) {
                        CompositionLocalProvider(LocalSongRatings provides ratings, LocalRate provides if (connected) ({ opened += it }) else null) { WithMenus(repository = repository) { content() } }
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
    private fun ComposeUiTest.star(n: Int) = row().performMouseInput { moveTo(Offset(60f, height / 2f)); click(Offset(width - 12f - (5 - n) * 26f - 13f, height / 2f)) }
    private fun ComposeUiTest.matched(ratings: SongRatings, subject: RatingSubject) {
        waitUntil(timeoutMillis = 5_000) { ratings.known(subject) != null }
        waitForIdle()
    }
    private fun ComposeUiTest.focused(open: ComposeUiTest.() -> Unit = { menu() }) {
        open()
        while (runCatching { row().assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)) }.isFailure) press(Key.DirectionDown)
    }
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
            matched(ratings, song.ratingSubject())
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
                assertEquals(listOf(RateRequest(song.ratingSubject(), RatingSubject(RatingKind.ALBUM, song.album, song.artist, ofSong = true, itemId = song.albumId), song.artworkUrl)), opened)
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
            waitUntil(timeoutMillis = 5_000) { ratings.looked.isNotEmpty() }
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

    @Test fun aMenuThatIsGoneAtOnceLooksNothingUp() {
        val ratings = MenuRatings { awaitCancellation() }
        songs(ratings) {
            mainClock.autoAdvance = false
            onNodeWithText(song.title).performMouseInput { rightClick() }
            mainClock.advanceTimeBy(250)
            row().assertExists()
            press(Key.Escape)
            mainClock.advanceTimeBy(2_000)
            assertEquals(emptyList<String>(), ratings.looked)
        }
    }

    @Test fun aSecondClickOnTheThreeDotsRatesNothingThoughAStarLiesThere() {
        val ratings = MenuRatings(song.ratingSubject() to 0)
        var top by mutableStateOf(0)
        // too low for the menu to fit below the button or above it
        screen(ratings, height = 560f, content = {
            // a new row each time, as the second click can open something else from the last one
            key(top) { SongRow(song, false, false, onClick = {}, onToggleLike = {}, onPlayNext = {}, onAddToQueue = {}, onDownload = {}, onGoToAlbum = {}, onGoToArtist = {}, modifier = Modifier.padding(top = top.dp)) }
        }) {
            fun dots() {
                onNodeWithText(song.title).performMouseInput { moveTo(center) }
                waitForIdle()
                onAllNodesWithContentDescription(appString(R.string.text_more_4bab2d)).onFirst().performMouseInput { click() }
                waitForIdle()
            }
            val hit = (0..480 step 24).filter { y ->
                top = y
                dots()
                val before = opened.size
                onAllNodes(isRoot()).onFirst().performMouseInput { click(currentPosition) }
                waitForIdle()
                assertEquals("the row at $y", emptyList<Pair<String, Int>>(), ratings.sent)
                opened.size > before
            }
            assertTrue("no row had its button under the stars", hit.isNotEmpty())

            top = hit.first()
            opened.clear()
            focused { dots() }
            press(Key.Enter)
            assertEquals("the resting pointer picked no star", 1, opened.size)
            assertEquals(emptyList<Pair<String, Int>>(), ratings.sent)
            focused { dots() }
            press(Key.DirectionRight); press(Key.DirectionRight); press(Key.Enter)
            assertEquals("but the keys do", listOf(song.title to 2), ratings.sent)
        }
    }

    @Test fun aRowThatSlidesUnderARestingPointerRatesNothing() {
        val ratings = MenuRatings(song.ratingSubject() to 0)
        var above by mutableStateOf(0)
        screen(ratings, content = { Column(Modifier.width(300.dp).padding(top = above.dp)) { SongRateItem(song) {} } }) {
            row().performMouseInput { moveTo(Offset(width - 25f, 40f)) }
            above = 20
            waitForIdle()
            onAllNodes(isRoot()).onFirst().performMouseInput { click(currentPosition) }
            assertEquals(1, opened.size)
            assertEquals(emptyList<Pair<String, Int>>(), ratings.sent)
        }
    }

    @Test fun shortcutsPassTheStarsByAndTheKeysSayWhatTheyPick() {
        val ratings = MenuRatings(song.ratingSubject() to 2)
        songs(ratings) {
            focused()
            for (key in listOf(Key.DirectionRight, Key.DirectionLeft)) for (held in 0..3) {
                val event = KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = held == 0, isMetaPressed = held == 1, isAltPressed = held == 2, isShiftPressed = held == 3)
                assertFalse("$event", onAllNodes(isRoot()).onLast().performKeyPress(event))
            }
            waitForIdle()
            row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 2)))
            press(Key.DirectionRight)
            row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 3)))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(3f, 0f..5f, 4)))
            // some keyboards need shift for a digit
            onAllNodes(isRoot()).onLast().performKeyPress(KeyEvent(Key.Four, KeyEventType.KeyDown, codePoint = '4'.code, isShiftPressed = true))
            assertEquals(listOf(song.title to 4), ratings.sent)
        }
    }

    @Test fun rightToLeftCountsFromTheRight() {
        val ratings = MenuRatings(song.ratingSubject() to 1)
        screen(ratings, content = { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { SongRow(song, false, false, onClick = {}, onToggleLike = {}) } }) {
            menu()
            row().performMouseInput { moveTo(center); click(Offset(12f + 13f, height / 2f)) }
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
            matched(ratings, album.ratingSubject())
            star(3)
            assertEquals(listOf(album.title), ratings.looked)
            assertEquals(listOf(album.title to 3), ratings.sent)
            row().performMouseInput { click(Offset(60f, height / 2f)) }
            assertEquals(listOf(RateRequest(null, album.ratingSubject(), album.artworkUrl)), opened)
        }
        listOf("playlist", "artist", "smart", "liked").forEach { kind -> menuOf(CollectionItem(kind, "x", "X")) { onAllNodesWithText(rate).assertCountEquals(0) } }
        // listenbrainz knows no albums
        menuOf(album.asCollection(), MenuRatings(answer = found).apply { accounts.value = RatingAccounts(listenBrainz = "alex") }) { onAllNodesWithText(rate).assertCountEquals(0) }
    }

    private fun session(type: ServerType) = Session("https://$type.invalid", "Listener", "", "token", type, "listener")
    // a source that has only pages, which can wait or fail
    private fun source(type: ServerType, page: () -> DetailData = { error("nothing asks for a page") }) =
        Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            when {
                method.name == "getSession" -> session(type)
                method.name == "detail" -> page()
                method.returnType == Boolean::class.java -> false
                else -> null
            }
        } as MediaBackend
    private fun library(backend: MediaBackend) = MusicRepository({ backend }, DownloadManager(folder.newFolder(), { it }, { null }))
    private val waits = SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)
    private fun ComposeUiTest.pin() = onNodeWithText(appString(R.string.text_pin_to_library_7b01e2)).fetchSemanticsNode().positionInWindow.y

    @Test fun anAlbumWithoutItsArtistAsksItsPageAndMovesNothing() {
        val answer = CountDownLatch(1)
        val page = Samples.albumDetail.copy(info = Samples.albumDetail.info.copy(subtitle = "Album • 2024"))
        val item = CollectionItem("album", "a0", "Nocturne", "Album • 2024")
        screen(MenuRatings(album to 5), repository = library(source(ServerType.YOUTUBE_MUSIC) { answer.await(); page }), content = { CollectionMenu(item, expanded = true) {} }) {
            waitForIdle()
            row().assert(waits)
            val before = pin()
            answer.countDown()
            waitUntil(timeoutMillis = 5_000) { onAllNodes(hasStateDescription(appString(R.string.rate_menu_stars, 5))).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(before, pin(), 0f)
            row().performMouseInput { click(Offset(60f, height / 2f)) }
            assertEquals(listOf(album), opened.map { it.album })
        }
        // a list that has the year where others name the artist
        val yearly = Samples.albums[0].copy(artist = "2024").asCollection()
        val ratings = MenuRatings(answer = found)
        screen(ratings, repository = library(source(ServerType.YOUTUBE_MUSIC) { throw IOException("offline") }), content = { CollectionMenu(yearly, expanded = true) {} }) {
            waitForIdle()
            row().assert(waits)
            mainClock.advanceTimeBy(1_000)
            assertEquals("nobody is known to have made it", emptyList<String>(), ratings.looked)
        }
    }

    @Test fun booksNextToTheMusicNeitherHoldRateUpNorHaveIt() = runBlocking {
        val merged = MergedBackend(listOf(source(ServerType.SUBSONIC), source(ServerType.AUDIOBOOKSHELF)), session(ServerType.SUBSONIC))
        fun of(type: ServerType) = Samples.albums[0].copy(id = mergeNamespace(session(type)) + MERGE_NAMESPACE_SEP + "a0").asCollection()
        val ratings = MenuRatings(album to 1)
        screen(ratings, repository = library(merged), content = { CollectionMenu(of(ServerType.SUBSONIC), expanded = true) {} }) {
            waitForIdle()
            star(4)
            assertEquals(listOf("Nocturne" to 4), ratings.sent)
        }
        val saved = folder.newFolder()
        val chapter = File(saved, "server/c.audio").apply { parentFile.mkdirs(); writeText("audio") }
        File(saved, "index.json").writeText(Gson().toJson(listOf(DownloadedSong("c", "Chapter", "Author", "The Book", "book", "", 60, chapter.path, "", spokenPart = SpokenPart("book")))))
        val downloads = DownloadManager(saved, { it }, { null })
        val leftOut = MusicRepository({ null }, downloads, serversLeftOut = { true })
        val offline = MusicRepository({ null }, downloads, offlineProvider = { true })
        assertEquals("The Book", leftOut.downloadedLibrary().collections.single().title)
        for ((repository, book) in listOf(library(merged) to of(ServerType.AUDIOBOOKSHELF), leftOut to CollectionItem("album", "book", "The Book", "Author"),
            leftOut to CollectionItem(DOWNLOADED_ALBUM, "book", "The Book", "Author"), offline to offline.allAlbums().single().asCollection())) screen(ratings, repository = repository, content = { CollectionMenu(book, expanded = true) {} }) {
            waitForIdle()
            pin()
            onAllNodesWithText(rate).assertCountEquals(0)
        }
    }

    @Test fun theLibraryRatesAlbumsUnderTheirArtistWhateverTheirLineSays() {
        val state = Samples.library(LibraryFilter.ALL)
        val saved = state.copy(filter = LibraryFilter.DOWNLOADED, downloads = DownloadedLibrary(state.songs.take(4), listOf(DownloadRow("a0", "album", "Nocturne", "Lunar Tide • 2024", "", 0xFF000000, saved = 4, total = 11))))
        for ((shown, layout) in listOf(state to PageLayout.SPOTLIGHT, state.copy(filter = LibraryFilter.ALBUMS) to PageLayout.CLASSIC, saved to PageLayout.CLASSIC)) {
            opened.clear()
            screen(MenuRatings(album to 5), prefs = UiPrefs(pageLayout = layout), repository = library(source(ServerType.SUBSONIC) { Samples.albumDetail }), content = {
                LibraryScreen(contentPadding = PaddingValues(), state = shown, username = "Mara", likedIds = emptySet(), currentSongId = "", isPlaying = false,
                    onFilter = {}, onSort = {}, onToggleLayout = {}, onOpenDrawer = {}, onPlayAll = { _, _ -> }, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> },
                    downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onOpenSearch = {}, onCreatePlaylist = { _, _, _ -> true }, onCreateSmart = {}, onImportM3u = {},
                    onOpenFolders = {}, onPlayCollection = { _, _ -> }, onShuffleCollection = { _, _ -> })
            }) {
                waitForIdle()
                if (shown === saved) { onNodeWithText(appString(R.string.downloaded_collections_tab)).performClick(); waitForIdle() }
                onAllNodesWithText("Nocturne").onFirst().performMouseInput { rightClick() }
                waitUntil(timeoutMillis = 5_000) { onAllNodes(hasStateDescription(appString(R.string.rate_menu_stars, 5))).fetchSemanticsNodes().isNotEmpty() }
                row().performMouseInput { click(Offset(60f, height / 2f)) }
                assertEquals("${shown.filter} in layout $layout", listOf(album), opened.map { it.album })
            }
        }
    }

    @Composable
    private fun Page(data: DetailData? = Samples.albumDetail, kind: String = "album") = DetailScreen(
        contentPadding = PaddingValues(), state = DetailUiState(loading = data == null, data = data), likedIds = emptySet(), currentSongId = "", isPlaying = false,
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

    @Test fun theIdsAServerHasForAnAlbumGoWithItFromListsAndItsPage() {
        val listed = Samples.albums[0].copy(mbid = "group", releaseMbid = "release")
        val page = Samples.albumDetail.run { copy(info = info.copy(mbid = "group", releaseMbid = "release")) }
        val known = album.copy(mbid = "group", partId = "release")
        assertEquals(List(4) { known }, listOf(listed.asCollection().rated, albumRow(listed).rated, heroesOf(HomeData(newReleases = listOf(listed))).single().asCollection()?.rated, page.ratingSubject()))
        screen(MenuRatings(album to 4), content = { Page(page) }) {
            waitForIdle()
            onNodeWithContentDescription(yours(4)).performClick()
            assertEquals(listOf(known), opened.map { it.album })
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

    // disconnecting forgets them here, and the match stays
    @Test fun afterANewLoginTheAlbumPageReadsItsStarsAgain() {
        val ratings = MenuRatings(album to 0).apply { website[album.title] = 4; accounts.value = RatingAccounts(musicBrainz = "alex", musicBrainzRefused = true) }
        var there by mutableStateOf(true)
        screen(ratings, content = { if (there) Page() }) {
            waitForIdle()
            assertEquals("a login that ended reads nothing", emptyList<String>(), ratings.read)
            ratings.accounts.value = RatingAccounts()
            waitForIdle()
            ratings.accounts.value = RatingAccounts(musicBrainz = "alex")
            waitForIdle()
            onNodeWithContentDescription(yours(4)).assertExists()
            there = false
            waitForIdle()
            there = true
            waitForIdle()
            assertEquals("known by now", listOf(album.title), ratings.read)
        }
    }

    @Test fun afterANewLoginTheMenuOfASongReadsItsStarsAgain() {
        val ratings = MenuRatings(song.ratingSubject() to 0).apply { accounts.value = RatingAccounts(musicBrainz = "alex", musicBrainzRefused = true) }
        songs(ratings) {
            fun ComposeUiTest.open(forMs: Long) { menu(); mainClock.advanceTimeBy(forMs); waitForIdle() }
            fun ComposeUiTest.close() { press(Key.Escape); onAllNodesWithText(rate).assertCountEquals(0) }
            open(1_000)
            close()
            assertEquals("a login that ended reads nothing", emptyList<String>(), ratings.read)
            ratings.accounts.value = RatingAccounts(musicBrainz = "alex")
            open(100)
            close()
            assertEquals("a menu opened for something else reads nothing", emptyList<String>(), ratings.read)
            repeat(3) { open(1_000); close() }
            assertEquals("not rated on the website, which is asked once", listOf(song.title), ratings.read)
            // the same person again, who rated it there meanwhile
            ratings.website[song.title] = 4
            ratings.accounts.value = RatingAccounts()
            ratings.accounts.value = RatingAccounts(musicBrainz = "alex")
            open(1_000)
            row().assert(hasStateDescription(appString(R.string.rate_menu_stars, 4)))
            close()
            open(1_000)
            assertEquals("known by now", List(2) { song.title }, ratings.read)
        }
    }

    @Test fun theWebsiteIsAskedOnceForEachLoginAboutAnAlbumWithoutStars() {
        val ratings = MenuRatings(album to 0)
        var there by mutableStateOf(true)
        screen(ratings, content = { if (there) Page() }) {
            fun visit(times: Int) = repeat(times) { there = true; waitForIdle(); there = false; waitForIdle() }
            visit(5)
            assertEquals(1, ratings.read.size)
            // the same person again, who may have rated it there meanwhile
            ratings.accounts.value = RatingAccounts()
            ratings.accounts.value = RatingAccounts(musicBrainz = "alex")
            visit(5)
            assertEquals(2, ratings.read.size)
        }
    }

    @Test fun aRatedAlbumsPageHasItsStarsFromTheFirstFrame() {
        val memory = MenuRatings(album to 4)
        // joined from several parts, as the real ones are
        val ratings = object : SongRatings by memory { override fun state(target: RatingTarget) = combine(memory.state(target), flowOf(Unit)) { state, _ -> state } }
        var data by mutableStateOf<DetailData?>(null)
        screen(ratings, content = { Page(data) }) {
            waitForIdle()
            mainClock.autoAdvance = false
            data = Samples.albumDetail
            while (onAllNodesWithText("Nocturne").fetchSemanticsNodes().isEmpty()) mainClock.advanceTimeByFrame()
            onNodeWithContentDescription(yours(4)).assertExists()
        }
    }

    @Test fun ratingAnAlbumFromItsMenuShowsOnThePageBehind() {
        val ratings = MenuRatings(answer = found)
        screen(LiveRatings(ratings), content = { Page() }) {
            onAllNodesWithContentDescription(appString(R.string.text_more_4bab2d)).onFirst().performClick()
            matched(ratings, album)
            star(4)
            waitForIdle()
            assertEquals(listOf(album.title to 4), ratings.sent)
            onNodeWithContentDescription(yours(4)).assertExists()
        }
    }

    @Test fun whatIsNoneOfTheseLeavesTheOpenPage() {
        val ratings = LiveRatings(MenuRatings(album to 4))
        screen(ratings, content = { Page() }) {
            waitForIdle()
            onNodeWithContentDescription(yours(4)).assertExists()
            ratings.chooseNone(album)
            waitForIdle()
            onAllNodesWithContentDescription(yours(4)).assertCountEquals(0)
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
                state = state.copy(current = state.current.copy(id = "next", title = "The next one"))
                waitForIdle()
                assertTrue("style $style: the menu goes with its song", onAllNodesWithText(rate).fetchSemanticsNodes().isEmpty())
                state = state.copy(current = state.current.copy(id = "radio:1"))
                waitForIdle()
                onAllNodesWithContentDescription(appString(R.string.text_more_4bab2d)).onFirst().performClick()
                waitForIdle()
                onNodeWithText(appString(R.string.text_visualizer_7177c7)).assertExists()
                assertTrue("style $style", onAllNodesWithText(rate).fetchSemanticsNodes().isEmpty())
            }
        }
    }
}

package com.aurora.music.ui.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaylistImporter
import com.aurora.music.data.PlaylistLinks
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.library.ImportPlaylistDialog
import com.aurora.music.ui.theme.AuroraTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalTestApi::class)
class ImportPlaylistDialogTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun cancelStopsAnImportThatIsStillSearching() {
        val asked = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val repository = MusicRepository({ null }, DownloadManager(temp.newFolder(), { "file://$it" }, { null }))
        val importer = PlaylistImporter(repository, PlaylistLinks(OkHttpClient())) {
            asked.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }
        var open by mutableStateOf(true)
        runSkikoComposeUiTest(size = Size(900f, 700f)) {
            setContent {
                AuroraTheme(UiPrefs()) { if (open) ImportPlaylistDialog(importer, onOpen = {}, onImported = {}, onDismiss = { open = false }) }
            }
            onNodeWithText(appString(R.string.import_link)).performTextReplacement("https://music.youtube.com/playlist?list=PLx")
            onNodeWithText(appString(R.string.import_start)).performClick()
            waitUntil(timeoutMillis = 5_000) { asked.isCompleted }
            onNodeWithText(appString(R.string.text_cancel_77dfd2)).assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 5_000) { stopped.isCompleted }
            assertFalse(open)
        }
    }
}

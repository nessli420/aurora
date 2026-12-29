package com.aurora.music.ui.screens.podcasts

import com.aurora.music.ui.components.edgePage
import com.aurora.music.ui.components.EdgeHeader
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.model.Album
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState

// the books on the user's servers, which the library keeps out of its albums
@Composable
fun AudiobooksScreen(
    contentPadding: PaddingValues,
    books: List<Album>,
    loading: Boolean,
    onBack: () -> Unit,
    onOpenBook: (Album) -> Unit,
) {
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Column(Modifier.fillMaxSize().padding(top = topInset).edgePage()) {
        EdgeHeader(appString(R.string.spoken_audiobooks), onBack) {
        }
        when {
            books.isEmpty() && loading -> LoadingState()
            books.isEmpty() -> EmptyState(Icons.AutoMirrored.Filled.MenuBook, appString(R.string.text_nothing_here_yet_e89225),
                Modifier.padding(top = 28.dp), subtitle = appString(R.string.spoken_audiobooks_empty))
            else -> LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
                items(books, key = { it.id }) { book -> PodcastRow(book.asPodcast(), onClick = { onOpenBook(book) }) }
            }
        }
    }
}

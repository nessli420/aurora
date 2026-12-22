package com.aurora.music.viewmodel

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.search.SearchController
import com.aurora.music.search.SearchFilters
import com.aurora.music.desktop.DesktopContainer
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SearchViewModel(private val container: DesktopContainer) : ViewModel() {
    private val search = SearchController(viewModelScope, container.librarySearch, { appString(R.string.text_could_not_search_this_source_try_again_a811fe) })
    val state: StateFlow<SearchUiState> = search.state

    val recentSearches: StateFlow<List<String>> =
        container.settingsStore.recentSearches.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch {
            container.offline.collect { search.refreshSources() }
        }
        viewModelScope.launch { container.accountEpoch.drop(1).collect { search.refreshSources() } }
        viewModelScope.launch { container.libraryReload.drop(1).collect { search.refreshSources() } }
        // lyrics found in your files while you search are looked through as well
        viewModelScope.launch { container.savedLyrics.version.drop(1).collect { search.lyricsAdded() } }
    }

    fun open() = search.open()
    fun onQuery(q: String) = search.onQuery(q)
    fun recall(recent: String) = search.recall(recent)
    fun retry() = search.run()

    // for words that come from elsewhere, like a station's song: the filters of the last search don't apply
    fun searchFor(query: String) { search.speak(query); commit() }

    fun selectSource(id: String) = search.selectSource(id)
    fun toggleLongForm() = search.toggleLongForm()
    fun setFilters(filters: SearchFilters) = search.setFilters(filters)

    fun commit() {
        viewModelScope.launch { container.settingsStore.addRecentSearch(search.typed) }
    }

    fun removeRecent(query: String) {
        viewModelScope.launch { container.settingsStore.removeRecentSearch(query) }
    }

    fun clearRecents() {
        viewModelScope.launch { container.settingsStore.clearRecentSearches() }
    }
}

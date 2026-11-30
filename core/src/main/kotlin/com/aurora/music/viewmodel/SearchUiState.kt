package com.aurora.music.viewmodel

import com.aurora.music.data.SOUNDCLOUD_LONG_FORM
import com.aurora.music.data.SearchResults
import com.aurora.music.data.SearchSourceChoice

data class SearchUiState(
    val query: String = "",
    val loading: Boolean = false,
    val results: SearchResults = SearchResults(),
    val sources: List<SearchSourceChoice> = emptyList(),
    val selectedSource: String = "discovery",
    val error: String? = null,
    val longForm: Boolean = false,
) {
    val searchSource get() = if (longForm) SOUNDCLOUD_LONG_FORM else selectedSource

    fun withSources(choices: List<SearchSourceChoice>): SearchUiState {
        val selected = choices.firstOrNull { it.id == selectedSource } ?: choices.firstOrNull { it.id != "library" }
        return copy(sources = choices, selectedSource = selected?.id ?: "discovery",
            longForm = longForm && selected?.id == "soundcloud", results = SearchResults())
    }
}

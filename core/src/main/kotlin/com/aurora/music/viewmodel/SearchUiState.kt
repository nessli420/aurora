package com.aurora.music.viewmodel

import com.aurora.music.data.SOUNDCLOUD_LONG_FORM
import com.aurora.music.data.SearchResults
import com.aurora.music.data.SearchSourceChoice
import com.aurora.music.data.ServerType
import com.aurora.music.search.SearchFilters
import com.aurora.music.search.SearchNote

data class SearchUiState(
    val query: String = "",
    val loading: Boolean = false,
    val results: SearchResults = SearchResults(),
    val sources: List<SearchSourceChoice> = emptyList(),
    val selectedSource: String = "discovery",
    val error: String? = null,
    val longForm: Boolean = false,
    val filters: SearchFilters = SearchFilters(),
    // what the source can't do with this search, and the catalogue it is about
    val note: SearchNote? = null,
    val catalogue: ServerType? = null,
    // nothing here can be searched for yet, such as "year:" or a filter this source has no use for
    val idle: Boolean = false,
    // the search [results] belong to, which stays the last one until the first results of the next are in
    val resultsFor: String = "",
) {
    val searchSource get() = if (longForm) SOUNDCLOUD_LONG_FORM else selectedSource
    val searching get() = !idle && (query.isNotBlank() || filters.narrows || longForm)

    fun withSources(choices: List<SearchSourceChoice>): SearchUiState {
        val selected = choices.firstOrNull { it.id == selectedSource } ?: choices.firstOrNull { it.id != "library" }
        return copy(sources = choices, selectedSource = selected?.id ?: "discovery",
            longForm = longForm && selected?.id == "soundcloud", results = SearchResults())
    }
}

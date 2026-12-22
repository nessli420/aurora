package com.aurora.music.viewmodel

import com.aurora.music.data.RadioStation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RadioUiState(
    val loading: Boolean = false,
    val popular: List<RadioStation> = emptyList(),
    val results: List<RadioStation> = emptyList(),
    val query: String = "",
    val activeTag: String = "",
    val failed: Boolean = false,
) {
    // the popular stations, not what a search or genre found
    val browsing: Boolean get() = query.isBlank() && activeTag.isBlank()
}

// the radio page's stations, the same for both apps. what gets asked answers null when the directory can't be reached
class RadioController(
    private val scope: CoroutineScope,
    private val topStations: suspend () -> List<RadioStation>?,
    private val named: suspend (String) -> List<RadioStation>?,
    private val tagged: suspend (String) -> List<RadioStation>?,
) {
    private val _state = MutableStateFlow(RadioUiState())
    val state: StateFlow<RadioUiState> = _state.asStateFlow()

    // a search or genre takes the place of the last one, but not of the popular list on its way: closing it leads back there
    private var popularJob: Job? = null
    private var resultsJob: Job? = null

    init { loadPopular() }

    fun search(query: String) {
        val name = query.trim()
        if (name.isBlank()) clearSearch() else find(name, tag = "") { delay(PAUSE_MS); named(name) }
    }

    fun byTag(tag: String) = find(query = "", tag) { tagged(tag.lowercase()) }

    fun clearSearch() {
        resultsJob?.cancel()
        _state.update { RadioUiState(popular = it.popular, loading = popularJob?.isActive == true) }
        // they may have failed behind the search
        if (_state.value.popular.isEmpty()) loadPopular()
    }

    fun retry() {
        val now = _state.value
        when {
            now.query.isNotBlank() -> search(now.query)
            now.activeTag.isNotBlank() -> byTag(now.activeTag)
            else -> loadPopular()
        }
    }

    private fun loadPopular() {
        if (popularJob?.isActive == true) return
        _state.update { it.copy(loading = true, failed = false) }
        popularJob = scope.launch {
            val found = topStations()
            ensureActive()
            _state.update {
                val known = it.copy(popular = found.orEmpty())
                if (it.browsing) known.copy(loading = false, failed = found == null) else known
            }
        }
    }

    private fun find(query: String, tag: String, ask: suspend () -> List<RadioStation>?) {
        resultsJob?.cancel()
        _state.update { it.copy(query = query, activeTag = tag, loading = true, failed = false) }
        resultsJob = scope.launch {
            val found = ask()
            ensureActive()
            _state.update { it.copy(results = found.orEmpty(), loading = false, failed = found == null) }
        }
    }

    private companion object { const val PAUSE_MS = 350L }
}

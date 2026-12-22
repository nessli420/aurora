package com.aurora.music.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.data.DuplicateFinder
import com.aurora.music.data.DuplicateGroup
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.util.tryLoad
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DuplicatesUiState(
    val loading: Boolean = true,
    val scanned: Int = 0,
    val groups: List<DuplicateGroup> = emptyList(),
    val error: String? = null,
)

class DuplicatesViewModel(private val container: DesktopContainer) : ViewModel() {
    private val _state = MutableStateFlow(DuplicatesUiState())
    val state: StateFlow<DuplicatesUiState> = _state.asStateFlow()

    init { scan() }

    fun scan() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            tryLoad { container.repository.librarySongs(5000) }
                .onSuccess { songs -> _state.update { it.copy(loading = false, scanned = songs.size, groups = DuplicateFinder.find(songs)) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = loadErrorText(e, container.repository.activeSession)) } }
        }
    }
}

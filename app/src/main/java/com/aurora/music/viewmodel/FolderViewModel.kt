package com.aurora.music.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.AuroraApplication
import com.aurora.music.data.FolderContent
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FolderUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val content: FolderContent? = null,
)

/** One level of the folder/file-tree browser (each navigation push gets its own VM instance). */
class FolderViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as AuroraApplication).container
    private val _state = MutableStateFlow(FolderUiState())
    val state: StateFlow<FolderUiState> = _state.asStateFlow()

    private var loadedId: String? = null
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            container.libraryReload.drop(1).collect {
                if (!_state.value.refreshing) loadedId?.let { loadContent(it) }
            }
        }
    }

    fun load(folderId: String) {
        if (folderId == loadedId) return
        loadedId = folderId
        _state.update { it.copy(loading = true, content = null) }
        loadContent(folderId)
    }

    private fun loadContent(folderId: String) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val content = container.repository.browseFolder(folderId)
            ensureActive()
            _state.update { it.copy(loading = false, content = content) }
        }
    }

    fun refresh() {
        val folderId = loadedId ?: return
        if (_state.value.refreshing) return
        loadJob?.cancel()
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                val path = (_state.value.content?.id ?: folderId).takeIf { it.startsWith("/") }
                container.rescanLocalLibrary(folder = path)
                val content = container.repository.browseFolder(folderId)
                _state.update { it.copy(loading = false, content = content) }
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }
}

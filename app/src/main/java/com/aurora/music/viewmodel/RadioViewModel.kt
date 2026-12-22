package com.aurora.music.viewmodel

import com.aurora.music.localization.appString
import com.aurora.music.R

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.AuroraApplication
import com.aurora.music.data.RadioStation
import com.aurora.music.data.observeInternetRadioStations
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class RadioViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as AuroraApplication).container

    private val stations = RadioController(viewModelScope, { container.radioBrowser.topStations() },
        { container.radioBrowser.search(it) }, { container.radioBrowser.byTag(it) })
    val state: StateFlow<RadioUiState> = stations.state

    val serverStations = container.repository.observeInternetRadioStations(
        container.sessionReady, container.accountEpoch, container.libraryReload, container.offline,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), emptyList())

    val favorites: StateFlow<List<RadioStation>> =
        container.settingsStore.radioFavorites.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun search(query: String) = stations.search(query)
    fun byTag(tag: String) = stations.byTag(tag)
    fun clearSearch() = stations.clearSearch()
    fun retry() = stations.retry()

    fun isFavorite(uuid: String): Boolean = favorites.value.any { it.uuid == uuid }

    fun toggleFavorite(station: RadioStation) {
        viewModelScope.launch {
            if (isFavorite(station.uuid)) container.settingsStore.deleteRadioStation(station.uuid)
            else container.settingsStore.saveRadioStation(station)
        }
    }

    fun addCustom(name: String, url: String) {
        val clean = url.trim()
        if (clean.isBlank()) return
        val station = RadioStation(
            uuid = "custom:${clean.hashCode()}",
            name = name.trim().ifBlank { clean.toHttpHostOrUrl() },
            streamUrl = clean,
            tags = appString(R.string.text_custom_081ae3),
            custom = true,
        )
        viewModelScope.launch { container.settingsStore.saveRadioStation(station) }
    }

    fun registerPlay(station: RadioStation) {
        viewModelScope.launch { container.radioBrowser.registerClick(station.uuid) }
    }

    private fun String.toHttpHostOrUrl(): String =
        runCatching { android.net.Uri.parse(this).host ?: this }.getOrDefault(this)
}

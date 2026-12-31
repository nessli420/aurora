package com.aurora.music.ui.whatsnew

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.aurora.music.BuildConfig
import com.aurora.music.R
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.rating.RatingPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** One new feature in the tour. [route] adds a "Try it" button; [preview] replaces the plain icon art. */
data class WhatsNewFeature(
    val icon: ImageVector,
    @StringRes val title: Int,
    @StringRes val body: Int,
    val route: String? = null,
    val preview: (@Composable () -> Unit)? = null,
)

data class WhatsNewRelease(val version: String, val features: List<WhatsNewFeature>, val fixes: List<Int> = emptyList())

/**
 * Release notes for the update tour, newest first. A release shows once versionName reaches its version.
 * Each feature needs its whats_new_* strings in every locale; keep the desktop catalog in step.
 */
object WhatsNewCatalog {
    val releases: List<WhatsNewRelease> = listOf(
        WhatsNewRelease(
            "4.3.0",
            features = listOf(
                // rate shows in the menus only once an account is connected, so this opens the place to do that
                WhatsNewFeature(Icons.Filled.Star, R.string.whats_new_rating_title, R.string.whats_new_rating_body,
                    Routes.SETTINGS_INTEGRATION_MUSICBRAINZ) { RatingPreview() },
                WhatsNewFeature(Icons.Filled.Palette, R.string.theme_lights_name, R.string.whats_new_lights_body,
                    Routes.SETTINGS_APPEARANCE_THEMES) { LightsThemePreview() },
            ),
        ),
        WhatsNewRelease(
            "4.2.0",
            features = listOf(
                WhatsNewFeature(Icons.Filled.Explore, R.string.whats_new_explore_title, R.string.whats_new_explore_body, Routes.EXPLORE),
                // Android only: desktop has no Cover player
                WhatsNewFeature(Icons.Filled.Album, R.string.whats_new_cover_title, R.string.whats_new_cover_body,
                    Routes.SETTINGS_APPEARANCE_LAYOUTS),
                WhatsNewFeature(Icons.Filled.Tune, R.string.whats_new_find_songs_title, R.string.whats_new_find_songs_body, Routes.SEARCH),
                WhatsNewFeature(Icons.Filled.HighQuality, R.string.best_streams_title, R.string.whats_new_best_streams_body,
                    Routes.SETTINGS_PLAYBACK),
                WhatsNewFeature(Icons.Filled.Radio, R.string.whats_new_radio_title, R.string.whats_new_radio_body, Routes.RADIO),
                WhatsNewFeature(Icons.AutoMirrored.Filled.MenuBook, R.string.whats_new_audiobookshelf_title, R.string.whats_new_audiobookshelf_body,
                    Routes.SETTINGS_ACCOUNTS),
                // shown in the car, so there is no screen to open
                WhatsNewFeature(Icons.Filled.DirectionsCar, R.string.whats_new_car_title, R.string.whats_new_car_body),
                WhatsNewFeature(Icons.Filled.Devices, R.string.copy_title, R.string.whats_new_copy_body, Routes.SETTINGS_COPY),
                WhatsNewFeature(Icons.Filled.Checklist, R.string.whats_new_select_title, R.string.whats_new_select_body),
                // picked from the playing song's menu
                WhatsNewFeature(Icons.Filled.Search, R.string.whats_new_match_soundcloud_title, R.string.whats_new_match_soundcloud_body),
            ),
            fixes = listOf(
                R.string.whats_new_collection_menu, R.string.whats_new_suggestions, R.string.whats_new_automix_beats,
                R.string.whats_new_cast_streams, R.string.whats_new_connection, R.string.whats_new_right_version,
                R.string.whats_new_alarm_heard, R.string.whats_new_widget_closed, R.string.whats_new_sd_rescan,
                R.string.whats_new_offline_plays, R.string.whats_new_diagnostics,
            ).filterNot { BuildConfig.FDROID && it == R.string.whats_new_cast_streams },
        ),
        WhatsNewRelease(
            "4.1.0",
            features = listOf(
                WhatsNewFeature(Icons.Filled.Layers, R.string.home_all_sources, R.string.whats_new_library_all_body,
                    Routes.LIBRARY),
                WhatsNewFeature(Icons.Filled.OfflinePin, R.string.whats_new_offline_title, R.string.whats_new_offline_body,
                    Routes.LIBRARY),
                WhatsNewFeature(Icons.Filled.Search, R.string.soundcloud_dj_sets_podcasts, R.string.whats_new_soundcloud_body,
                    Routes.SEARCH),
                WhatsNewFeature(Icons.Filled.AutoAwesome, R.string.whats_new_recaps_title, R.string.whats_new_recaps_body,
                    Routes.STATS),
                WhatsNewFeature(Icons.Filled.Download, R.string.history_import_title, R.string.history_import_summary,
                    Routes.SETTINGS_HISTORY_IMPORT),
                WhatsNewFeature(Icons.Filled.Folder, R.string.local_folders_title, R.string.whats_new_sd_folder_body,
                    Routes.SETTINGS_SOURCES),
            ),
            fixes = listOf(
                R.string.whats_new_android_auto, R.string.whats_new_album_order, R.string.whats_new_playlist_autosave,
                R.string.whats_new_seek, R.string.whats_new_find_playing, R.string.whats_new_undo_queue,
                R.string.whats_new_playing_indicator, R.string.whats_new_liked_artwork,
            ),
        ),
        WhatsNewRelease(
            "4.0.0",
            features = listOf(
                WhatsNewFeature(Icons.Filled.Dashboard, R.string.whats_new_layouts_title, R.string.whats_new_layouts_body,
                    Routes.SETTINGS_APPEARANCE_LAYOUTS),
                WhatsNewFeature(Icons.Filled.AutoAwesome, R.string.whats_new_foryou_title, R.string.whats_new_foryou_body, Routes.HOME),
                WhatsNewFeature(Icons.Filled.Lightbulb, R.string.whats_new_genius_title, R.string.whats_new_genius_body,
                    Routes.SETTINGS_INTEGRATIONS),
                WhatsNewFeature(Icons.Filled.Forum, R.string.whats_new_yt_comments_title, R.string.whats_new_yt_comments_body),
                WhatsNewFeature(Icons.Filled.Folder, R.string.whats_new_spotify_folders_title, R.string.whats_new_spotify_folders_body,
                    Routes.LIBRARY),
                // Android only: desktop has no Spotify mirror
                WhatsNewFeature(Icons.Filled.Sync, R.string.whats_new_spotify_mirror_title, R.string.whats_new_spotify_mirror_body,
                    Routes.SETTINGS_PLAYBACK),
                WhatsNewFeature(Icons.Filled.Favorite, R.string.whats_new_apple_library_title, R.string.whats_new_apple_library_body),
                WhatsNewFeature(Icons.Filled.Link, R.string.whats_new_song_menu_title, R.string.whats_new_song_menu_body),
            ),
            fixes = listOf(R.string.whats_new_fix_marquee, R.string.whats_new_fix_motion, R.string.whats_new_fix_glass,
                R.string.whats_new_fix_appearance, R.string.whats_new_fix_swipe, R.string.whats_new_fix_open_player,
                R.string.whats_new_fix_back, R.string.whats_new_fix_sd_card, R.string.whats_new_fix_heart,
                R.string.whats_new_fix_soundcloud_history, R.string.whats_new_fix_source_picker, R.string.whats_new_fix_about),
        ),
        WhatsNewRelease(
            "3.4.0",
            features = listOf(
                WhatsNewFeature(Icons.Filled.Description, R.string.whats_new_paper_title, R.string.whats_new_paper_body,
                    Routes.SETTINGS_APPEARANCE_THEMES) { PaperThemePreview() },
                // Android only: desktop has no launcher icon to switch
                WhatsNewFeature(Icons.Filled.Apps, R.string.whats_new_paper_icon_title, R.string.whats_new_paper_icon_body,
                    Routes.SETTINGS_APPEARANCE_THEMES) { PaperIconPreview() },
                WhatsNewFeature(Icons.Filled.AllInclusive, R.string.whats_new_autoplay_title, R.string.whats_new_autoplay_body,
                    Routes.SETTINGS_PLAYBACK) { AutoplayPreview() },
            ),
        ),
        WhatsNewRelease(
            "3.3.1",
            features = listOf(
                WhatsNewFeature(Icons.Filled.Search, R.string.whats_new_search_title, R.string.whats_new_search_body,
                    Routes.SETTINGS) { SettingsSearchPreview() },
                WhatsNewFeature(Icons.Filled.FilterAlt, R.string.whats_new_sort_title, R.string.whats_new_sort_body,
                    Routes.LIBRARY) { TrackSortPreview() },
                WhatsNewFeature(Icons.Filled.Layers, R.string.whats_new_tabs_title, R.string.whats_new_tabs_body,
                    Routes.LIBRARY) { LibraryTabsPreview() },
                WhatsNewFeature(Icons.Filled.Radio, R.string.whats_new_dj_title, R.string.whats_new_dj_body),
                WhatsNewFeature(Icons.Filled.Download, R.string.whats_new_downloads_title, R.string.whats_new_downloads_body,
                    Routes.LIBRARY),
            ),
            fixes = listOf(R.string.whats_new_fix_hours, R.string.whats_new_fix_spoken, R.string.whats_new_fix_genres,
                R.string.whats_new_fix_update_toast),
        ),
    )
}

/** Lets the settings page replay a release's tour; AuroraApp listens. */
object WhatsNewLauncher {
    private val requests = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val opened: SharedFlow<String> = requests
    fun open(version: String) { requests.tryEmit(version) }
}

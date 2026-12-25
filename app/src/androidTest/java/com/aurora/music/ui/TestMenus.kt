package com.aurora.music.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.aurora.music.AuroraApplication
import com.aurora.music.data.Follows
import com.aurora.music.ui.collection.CollectionConnection
import com.aurora.music.ui.collection.CollectionMenuHost
import com.aurora.music.ui.collection.CollectionMenus
import com.aurora.music.ui.collection.LocalCollectionMenus
import com.aurora.music.viewmodel.SongTaps

/** [content] with the menus of albums and playlists around it, which tell [calls] what they were asked to do. */
@Composable
internal fun WithMenus(calls: MutableList<String>, content: @Composable () -> Unit) {
    val container = (LocalContext.current.applicationContext as AuroraApplication).container
    val scope = rememberCoroutineScope()
    val menus = remember {
        CollectionMenus(container.repository, container.settingsStore,
            Follows(scope, container.repository, container.settingsStore.followedArtists) { _, _ -> }, scope, SongTaps(scope) { calls += "failed" },
            connection = { CollectionConnection("", null, offline = false, keepsDownloads = false) },
            likedIds = { emptySet() },
            play = { kind, id, songs, _, _ -> calls += "play $kind $id ${songs.size}" },
            addToQueue = { calls += "queue ${it.size}" },
            toggleLike = { id, kind -> calls += "like $kind $id" },
            open = { kind, id -> calls += "open $kind $id" },
            editSmart = { calls += "rules $it" },
            save = { title, _ -> calls += "save $title" },
            message = { calls += it },
        )
    }
    CompositionLocalProvider(LocalCollectionMenus provides menus) {
        content()
        CollectionMenuHost(menus)
    }
}

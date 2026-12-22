package com.aurora.music.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import com.aurora.music.data.AppContainer

/** Opens songs the way the main player does, for players beside it that never touch the queue, the play history or scrobbling. */
@OptIn(UnstableApi::class)
fun sideSources(context: Context, container: AppContainer): YoutubeMediaSourceFactory {
    val resolver = container.youtubeResolver
    val data = ResolvingDataSource.Factory(resolver.failover.factory(DefaultDataSource.Factory(context), StreamFailover.youtube(container.http),
        OkHttpDataSource.Factory(container.http))) { spec ->
        when (spec.uri.scheme) {
            "aurora-yt" -> spec.withUri(Uri.parse(resolver.resolveSentinel(spec.uri) ?: throw YoutubeStreamException("This YouTube stream is unavailable.")))
            "aurora-extension" -> spec.withUri(container.extensions.resolve(spec.uri))
            else -> spec
        }
    }
    return YoutubeMediaSourceFactory(KnownLengthSources(data, DefaultExtractorsFactory()), resolver,
        preferred = { PreferredPlayback.resolve(context, container.repository, it, container::localCopy, container.serverMedia::signed) },
        soundcloud = container::resolveSoundCloud, standIn = container::playOrStandIn)
}

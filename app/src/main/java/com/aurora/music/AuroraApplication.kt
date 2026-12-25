package com.aurora.music

import android.app.Activity
import android.app.Application
import android.app.Application.ActivityLifecycleCallbacks
import android.os.Bundle
import android.util.Log
import coil.size.pxOrElse
import com.aurora.music.data.AppContainer
import com.aurora.music.data.appLogOf
import com.aurora.music.diagnostics.Diagnostics
import com.aurora.music.util.AppLog
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

class AuroraApplication : Application(), coil.ImageLoaderFactory, androidx.lifecycle.ViewModelStoreOwner,
    androidx.lifecycle.HasDefaultViewModelProviderFactory {
    // the player view model outlives a swiped-away activity so background playback keeps its sleep timer and autoplay
    override val viewModelStore = androidx.lifecycle.ViewModelStore()
    override val defaultViewModelProviderFactory: androidx.lifecycle.ViewModelProvider.Factory
        get() = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(this)

    @Volatile private var startedActivities = 0
    internal val hasVisibleActivity: Boolean get() = startedActivities > 0
    private val built = FutureTask(Callable { AppContainer(this, ::hasVisibleActivity).also { it.aiDjMode; it.recoverDiagnostics() } })
    @Volatile private var builder: Thread? = null

    // throws like the old lateinit before onCreate or from inside the build, so a provider never waits forever
    val container: AppContainer
        get() {
            val owner = builder
            if (owner == null || owner === Thread.currentThread()) throw UninitializedPropertyAccessException("container has not been initialized")
            return result()
        }

    private fun result(): AppContainer = try { built.get() } catch (e: ExecutionException) { throw e.cause ?: e }

    override fun onCreate() {
        super.onCreate()
        com.aurora.music.data.artwork.ArtworkUrls.useAndroidApplicationId(packageName)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { if (startedActivities++ == 0) Diagnostics.action { "Aurora comes to the front" } }
            override fun onActivityStopped(activity: Activity) { if (--startedActivities == 0) Diagnostics.action { "Aurora goes to the background" } }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        val kept = appLogOf(this)
        val writer = Executors.newSingleThreadExecutor { work -> Thread(work, "app-log").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
        val crash = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // on this thread, as nothing else gets a turn anymore
            runCatching { kept.write(AppLog.Level.ERROR, "Crash", "Uncaught exception on ${thread.name}", error) }
            runCatching { Diagnostics.crashed(thread.name, error) }
            crash?.uncaughtException(thread, error)
        }
        AppLog.sink = { level, tag, message, error ->
            writer.execute { kept.write(level, tag, message, error) }
            when (level) {
                AppLog.Level.DEBUG -> if (error == null) Log.d(tag, message) else Log.d(tag, message, error)
                AppLog.Level.WARN -> if (error == null) Log.w(tag, message) else Log.w(tag, message, error)
                AppLog.Level.ERROR -> if (error == null) Log.e(tag, message) else Log.e(tag, message, error)
            }
        }
        com.aurora.music.localization.AppStrings.initialize(this)
        // main waits on it; raise only the nice value so threads it spawns keep default priority
        builder = thread(name = "container") {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            built.run()
            result()
        }
    }

    // upgrading before coil's cache key also replaces small art saved in queues, history and playlists
    override fun newImageLoader() = coil.ImageLoader.Builder(this)
        .components {
            add(coil.map.Mapper<String, String> { data, options ->
                com.aurora.music.data.remote.YouTubeMusicParser.sized(data, options.size.width.pxOrElse { 0 }, options.size.height.pxOrElse { 0 })
            })
            // rows and grids read small saved copies instead of decoding the full art each time
            add(com.aurora.music.data.artwork.CoverThumbnailInterceptor)
            add(com.aurora.music.data.artwork.CoverThumbnailKeyer)
            add(com.aurora.music.data.artwork.CoverThumbnailFetcher.Factory { container.coverThumbnails })
        }
        .okHttpClient { container.http.newBuilder().addInterceptor(com.aurora.music.data.remote.YouTubeArtworkFallback).build() }
        .build()

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        com.aurora.music.localization.AppStrings.refresh()
    }
}

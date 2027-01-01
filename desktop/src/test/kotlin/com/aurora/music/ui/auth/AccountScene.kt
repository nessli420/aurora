package com.aurora.music.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.aurora.music.data.UiPrefs
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.layout.WindowLayout
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.joinAfterPages
import com.aurora.music.ui.testing.saveTo
import com.aurora.music.ui.theme.AuroraTheme
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import org.junit.Assert.fail
import java.io.File
import java.nio.file.Files

internal val accountShots: File? = System.getenv("AURORA_SHOTS")?.let { File(it, "auth-profile") }

internal class AccountScene(
    private val name: String,
    val width: Int = 960,
    val height: Int = 900,
    prefs: UiPrefs = UiPrefs(),
    seed: suspend DesktopContainer.() -> Unit = {},
    content: @Composable () -> Unit,
) : AutoCloseable {
    private val environment = AccountEnvironment(seed)
    val container get() = environment.container
    val root get() = environment.root
    private val ui = EdtScene(width, height) { environment.Content(prefs, content) }

    fun settle(realMillis: Long = 500): Image {
        val until = System.currentTimeMillis() + realMillis
        val shown = ui.millis + realMillis // a busy computer draws fewer frames, so animations get their full time too
        var image = ui.frame(32)
        while (System.currentTimeMillis() < until || ui.millis < shown) {
            Thread.sleep(15)
            image = ui.frame(32)
        }
        return image
    }

    /** Moves animations on by [millis], however long the computer takes to draw them. */
    fun play(millis: Long): Image {
        repeat((millis / 32).toInt()) { ui.frame(32) }
        return ui.frame(32)
    }

    fun click(x: Float, y: Float) {
        ui.click(x, y)
        settle(300)
    }

    fun hold(x: Float, y: Float, heldMillis: Long) {
        ui.hold(x, y, heldMillis)
        settle(300)
    }

    fun shot(suffix: String = ""): Image = settle().saveTo(accountShots, "$name$suffix")

    fun <T> await(timeoutMillis: Long = 20_000, read: suspend DesktopContainer.() -> T, done: (T) -> Boolean): T {
        val until = System.currentTimeMillis() + timeoutMillis
        while (true) {
            val value = runBlocking { container.read() }
            if (done(value)) return value
            if (System.currentTimeMillis() > until) fail("never reached the expected state, last value: $value")
            settle(50)
        }
    }

    override fun close() {
        ui.close()
        environment.close()
    }
}

internal class AccountEnvironment(seed: suspend DesktopContainer.() -> Unit = {}) : AutoCloseable {
    val root: File = Files.createTempDirectory("aurora-account").toFile()
    val container = DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local")))
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private val storeOwner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }

    init { runBlocking { container.seed() } }

    @Composable
    fun Content(prefs: UiPrefs = UiPrefs(), content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalWindowLayout provides WindowLayout(1440, 900),
            LocalLifecycleOwner provides lifecycleOwner,
            LocalViewModelStoreOwner provides storeOwner,
            LocalDesktopContainer provides container,
        ) {
            AuroraTheme(prefs) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() }
            }
        }
    }

    override fun close() {
        storeOwner.viewModelStore.clear()
        container.close()
        container.scope.coroutineContext.job.joinAfterPages()
        root.deleteRecursively()
    }
}

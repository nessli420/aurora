package com.aurora.music.data.updates

import android.content.Context
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.BuildConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class AppUpdaterDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val updater = AppUpdater(context)

    @Test fun rejectsTruncatedTamperedAndMislabeledApks() {
        val installedApk = File(context.applicationInfo.sourceDir)
        val version = requireNotNull(AppVersion.parse(BuildConfig.VERSION_NAME))
        val release = AppRelease("V${BuildConfig.VERSION_NAME}", version, GitHubRelease.RELEASES_URL,
            ReleaseApk("", installedApk.length(), null))
        val truncated = release.copy(apk = release.apk!!.copy(size = installedApk.length() + 1))
        assertTrue(runCatching { updater.validateApk(truncated, installedApk) }.exceptionOrNull()?.message.orEmpty().contains("incomplete"))
        val tampered = release.copy(apk = release.apk!!.copy(sha256 = "0".repeat(64)))
        assertTrue(runCatching { updater.validateApk(tampered, installedApk) }.exceptionOrNull()?.message.orEmpty().contains("verified"))
        // A correctly signed APK must still have a higher version code.
        assertTrue(runCatching { updater.validateApk(release, installedApk) }.exceptionOrNull()?.message.orEmpty().contains("version information"))
        val foreignApk = File(instrumentation.context.applicationInfo.sourceDir)
        val foreign = release.copy(apk = release.apk!!.copy(size = foreignApk.length()))
        assertTrue(runCatching { updater.validateApk(foreign, foreignApk) }.exceptionOrNull()?.message.orEmpty().contains("signing key"))
    }

    @Test fun fdroidVersionAsksGithubOnlyWhileTheSwitchIsOn() {
        assumeTrue(BuildConfig.FDROID)
        val requests = AtomicInteger()
        val github = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            answer(it.request())
        }.build()
        val prefs = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
        prefs.edit().putLong("download_id", Long.MAX_VALUE).putString("release", newRelease).commit()
        context.getSharedPreferences("fdroid", Context.MODE_PRIVATE).edit().clear().commit()
        val updater = AppUpdater(context, github)
        fun switch(on: Boolean) = instrumentation.runOnMainSync { updater.setEnabled(on) }
        fun checkFromEverywhere() {
            instrumentation.runOnMainSync { updater.checkForUpdate(); updater.checkForUpdate(force = true); updater.downloadUpdate() }
            instrumentation.waitForIdleSync()
        }

        // off at first, also with a download the normal version left behind
        checkFromEverywhere()
        assertFalse(updater.enabled.value)
        runBlocking { withTimeout(5_000) { while (prefs.contains("release")) delay(20) } }
        assertEquals(AppUpdateState(), updater.state.value)
        assertEquals(0, requests.get())

        switch(true)
        val release = runBlocking { withTimeout(5_000) { updater.state.first { it.checked } } }.release!!
        assertEquals(1, requests.get())
        assertEquals("V999.0.0", release.tag)
        // a copy with another signature is never offered an apk
        assertEquals(signedByAurora(context), release.apk?.url?.endsWith("-fdroid.apk") == true)
        assertEquals(!signedByAurora(context), updater.throughFdroid)

        assertTrue("remembered", AppUpdater(context, github).enabled.value)

        switch(false)
        runBlocking { withTimeout(5_000) { updater.state.first { it == AppUpdateState() } } }
        checkFromEverywhere()
        assertEquals(1, requests.get())
        assertFalse(prefs.contains("release"))
        assertFalse("remembered", AppUpdater(context, github).enabled.value)
    }

    @Test fun turningTheSwitchOffStopsARunningCheck() {
        assumeTrue(BuildConfig.FDROID)
        val asked = CountDownLatch(1)
        val answered = CountDownLatch(1)
        val github = OkHttpClient.Builder().addInterceptor {
            asked.countDown()
            answered.await()
            answer(it.request())
        }.build()
        context.getSharedPreferences("fdroid", Context.MODE_PRIVATE).edit().clear().commit()
        val updater = AppUpdater(context, github)
        instrumentation.runOnMainSync { updater.setEnabled(true) }
        runBlocking { withTimeout(5_000) { updater.state.first { it.checking } } }
        asked.await()
        instrumentation.runOnMainSync { updater.setEnabled(false) }
        runBlocking { withTimeout(5_000) { updater.state.first { it == AppUpdateState() } } }
        answered.countDown()
        // the late answer has time to arrive and must change nothing
        Thread.sleep(500)
        instrumentation.waitForIdleSync()
        assertEquals(AppUpdateState(), updater.state.value)
    }

    private val newRelease = listOf("universal", "fdroid").joinToString(prefix = """{"tag_name":"V999.0.0","assets":[""", postfix = "]}") {
        """{"name":"Aurora-999.0.0-$it.apk","size":123,"browser_download_url":"https://github.com/nessli420/aurora/releases/download/V999.0.0/Aurora-999.0.0-$it.apk"}"""
    }

    private fun answer(request: Request) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body(newRelease.toResponseBody("application/json".toMediaType())).build()

    @Test fun providerOnlySharesTheUpdateDirectory() {
        val allowed = File(context.cacheDir, "updates/provider-test.apk").apply { parentFile!!.mkdirs(); writeText("test") }
        // on android 8 to 10 other apps may write here, so nothing in it is offered to the installer
        val download = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "updates/Aurora.apk")
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", allowed)
            assertEquals("content", uri.scheme)
            assertEquals("application/vnd.android.package-archive", context.contentResolver.getType(uri))
            assertEquals("test", context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
            listOf(File(context.cacheDir, "private.txt"), download).forEach { other ->
                assertTrue(runCatching { FileProvider.getUriForFile(context, "${context.packageName}.updates", other) }.isFailure)
            }
        } finally {
            allowed.delete()
        }
    }
}

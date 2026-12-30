package com.aurora.music.data.updates

import com.aurora.music.localization.appString
import com.aurora.music.R

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import androidx.core.content.FileProvider
import com.aurora.music.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

enum class UpdateDownload { IDLE, DOWNLOADING, VERIFYING, READY }

data class AppUpdateState(
    val release: AppRelease? = null,
    val checking: Boolean = false,
    val checked: Boolean = false,
    val download: UpdateDownload = UpdateDownload.IDLE,
    val progress: Float? = null,
    val waitingForNetwork: Boolean = false,
    val error: String? = null,
) {
    val updateAvailable: Boolean get() = release?.version?.let {
        val installed = AppVersion.parse(BuildConfig.VERSION_NAME)
        installed != null && it > installed
    } == true
}

// copies the download to where only aurora can write and checks that copy, so what was checked is what gets installed
internal fun stageUpdate(download: File, copy: File, verify: (File) -> Unit) {
    // an update nobody installs yet is staged at every start, and the copy of the last one is still good
    if (copy.isFile && runCatching { verify(copy) }.isSuccess) return
    copy.parentFile?.mkdirs()
    copy.delete()
    try {
        if (download.isFile) download.copyTo(copy)
        verify(copy)
    } catch (e: Exception) {
        copy.delete()
        throw e
    }
}

class AppUpdater(context: Context, base: OkHttpClient = OkHttpClient()) {
    val supportsReleaseUpdates = BuildConfig.SUPPORTS_RELEASE_UPDATES
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // a file of its own, so no backup can bring the switch along
    private val answers = context.getSharedPreferences("fdroid", Context.MODE_PRIVATE)
    private val switch = MutableStateFlow(!BuildConfig.FDROID || answers.getBoolean("github_updates", false))
    val enabled = switch.asStateFlow()
    private val downloads = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    private val client = base.newBuilder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    private val mutableState = MutableStateFlow(AppUpdateState())
    val state = mutableState.asStateFlow()
    // an apk from github can't be installed over this copy
    val throughFdroid by lazy { BuildConfig.FDROID && !signedByAurora(this.context) }
    private var on = switch.value
    private var checkJob: Job? = null
    @Volatile private var checkCall: Call? = null
    private var downloadJob: Job? = null
    private var lastCheck = 0L
    private var releaseJson: String? = null
    private val apkFile: File get() = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "updates/Aurora.apk")
    // before android 11 other apps may write to the folder above
    private val checkedApk: File get() = File(context.cacheDir, "updates/Aurora.apk")

    init {
        if (on) restoreDownload()
        if (BuildConfig.FDROID) scope.launch {
            switch.collect { wanted ->
                if (!wanted) turnOff()
                else if (!on) {
                    on = true
                    checkForUpdate()
                }
            }
        }
    }

    fun setEnabled(value: Boolean) {
        answers.edit().putBoolean("github_updates", value).apply()
        switch.value = value
    }

    private suspend fun turnOff() {
        on = false
        checkJob?.cancel()
        checkCall?.cancel()
        mutableState.value = AppUpdateState()
        // a copy that is being checked has to end before its file can go
        downloadJob?.cancelAndJoin()
        withContext(Dispatchers.IO) { clearDownload() }
        lastCheck = 0L
        releaseJson = null
        mutableState.value = AppUpdateState()
    }

    private fun readRelease(json: String) = GitHubRelease.parse(json, BuildConfig.FDROID)
        .let { if (throughFdroid) it.copy(apk = null) else it }

    private fun restoreDownload() {
        val saved = prefs.getString("release", null)
        val id = prefs.getLong("download_id", -1)
        if (supportsReleaseUpdates && saved != null && id != -1L) {
            val release = runCatching { readRelease(saved) }.getOrNull()
            val restored = AppUpdateState(release = release, checked = true)
            if (release?.apk != null && restored.updateAvailable) {
                releaseJson = saved
                mutableState.value = restored.copy(download = UpdateDownload.DOWNLOADING)
                downloadJob = scope.launch { monitorDownload(id, release) }
            } else {
                mutableState.update { it.copy(download = UpdateDownload.VERIFYING) }
                downloadJob = scope.launch {
                    withContext(Dispatchers.IO) { clearDownload() }
                    mutableState.update { it.copy(download = UpdateDownload.IDLE) }
                    checkForUpdate()
                }
            }
        }
    }

    fun checkForUpdate(force: Boolean = false) {
        if (!supportsReleaseUpdates) return
        if (!on) return
        if (checkJob?.isActive == true || state.value.download != UpdateDownload.IDLE) return
        if (!force && lastCheck != 0L && SystemClock.elapsedRealtime() - lastCheck < TimeUnit.HOURS.toMillis(1)) return
        lastCheck = SystemClock.elapsedRealtime()
        mutableState.update { it.copy(checking = true, error = null) }
        checkJob = scope.launch {
            try {
                val json = withContext(Dispatchers.IO) {
                    val request = Request.Builder().url(GitHubRelease.LATEST_API)
                        .header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", "2022-11-28")
                        .header("User-Agent", "Aurora/${BuildConfig.VERSION_NAME}").build()
                    val call = client.newCall(request).also { checkCall = it }
                    ensureActive()
                    call.execute().use { response ->
                        if (response.code == 403 || response.code == 429) throw IOException(appString(R.string.text_github_is_busy_try_again_later_83f29b))
                        if (response.code == 404) throw IOException(appString(R.string.text_no_public_release_is_available_yet_54a115))
                        if (!response.isSuccessful) throw IOException(appString(R.string.text_couldn_t_check_for_updates_try_again_later_e70d9d))
                        response.body?.string() ?: throw IOException(appString(R.string.text_github_returned_an_empty_response_06f1d4))
                    }
                }
                val release = readRelease(json)
                releaseJson = json
                mutableState.update { it.copy(release = release, checking = false, checked = true, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                mutableState.update { it.copy(checking = false, error = when (e) {
                    is java.net.UnknownHostException, is java.net.SocketTimeoutException -> appString(R.string.text_couldn_t_reach_github_check_your_connection_and_try_again_47aff9)
                    is IOException -> e.message ?: appString(R.string.text_couldn_t_check_for_updates_try_again_a15f1d)
                    else -> appString(R.string.text_couldn_t_read_the_github_release_try_again_later_309d84)
                }) }
            }
        }
    }

    fun downloadUpdate() {
        if (!on) return
        val current = state.value
        val release = current.release ?: return
        val apk = release.apk ?: return
        if (!current.updateAvailable || current.checking || current.download != UpdateDownload.IDLE || downloadJob?.isActive == true) return
        mutableState.update { it.copy(download = UpdateDownload.DOWNLOADING, progress = null, error = null) }
        downloadJob = scope.launch {
            try {
                val id = withContext(Dispatchers.IO + NonCancellable) {
                    clearDownload()
                    check(apkFile.parentFile?.mkdirs() == true || apkFile.parentFile?.isDirectory == true)
                    val request = DownloadManager.Request(Uri.parse(apk.url))
                        .setTitle("Aurora ${release.tag}")
                        .setDescription(appString(R.string.text_app_update_45b5d1))
                        .setMimeType("application/vnd.android.package-archive")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                        .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "updates/Aurora.apk")
                    downloads.enqueue(request).also { downloadId ->
                        prefs.edit().putLong("download_id", downloadId).putString("release", releaseJson).commit()
                    }
                }
                monitorDownload(id, release)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutableState.update { it.copy(download = UpdateDownload.IDLE, error = appString(R.string.text_couldn_t_start_the_download_check_available_storage_and_try_again_2afac7)) }
            }
        }
    }

    fun cancelDownload() {
        if (state.value.download == UpdateDownload.VERIFYING) return
        val previous = downloadJob
        previous?.cancel()
        // Keep actions disabled until the previous download and its file have been removed.
        mutableState.update { it.copy(download = UpdateDownload.VERIFYING) }
        downloadJob = scope.launch {
            // it may still be handing the download to android
            withContext(NonCancellable) { previous?.join() }
            withContext(Dispatchers.IO) { clearDownload() }
            mutableState.update { it.copy(download = UpdateDownload.IDLE, progress = null, waitingForNetwork = false, error = null) }
        }
    }

    fun reportInstallError() {
        mutableState.update { it.copy(error = appString(R.string.text_couldn_t_open_the_installer_you_can_also_download_the_update_from_c2a33f)) }
    }

    fun installerIntent(): Intent? {
        if (state.value.download != UpdateDownload.READY || !checkedApk.isFile) {
            mutableState.update { it.copy(download = UpdateDownload.IDLE, error = appString(R.string.text_the_downloaded_update_is_missing_download_it_again_8a84fc)) }
            return null
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", checkedApk)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private suspend fun monitorDownload(id: Long, release: AppRelease) {
        try {
            while (true) {
                val status = withContext(Dispatchers.IO) {
                    downloads.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                        check(cursor.moveToFirst()) { appString(R.string.text_the_download_was_removed_try_again_867dcc) }
                        val downloaded = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        Triple(cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)), downloaded, total)
                    }
                }
                when (status.first) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        mutableState.update { it.copy(download = UpdateDownload.VERIFYING, progress = 1f, waitingForNetwork = false) }
                        withContext(Dispatchers.IO) {
                            try {
                                stageUpdate(apkFile, checkedApk) { validateApk(release, it) }
                            } catch (_: IOException) {
                                error(appString(R.string.text_download_failed_check_your_connection_and_storage_then_try_again_3e9e00))
                            }
                        }
                        mutableState.update { it.copy(download = UpdateDownload.READY) }
                        return
                    }
                    DownloadManager.STATUS_FAILED -> error(appString(R.string.text_download_failed_check_your_connection_and_storage_then_try_again_3e9e00))
                    else -> mutableState.update { it.copy(
                        progress = if (status.third > 0) (status.second.toFloat() / status.third).coerceIn(0f, 1f) else null,
                        waitingForNetwork = status.first == DownloadManager.STATUS_PAUSED,
                    ) }
                }
                delay(750)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.IO) { clearDownload() }
            mutableState.update { it.copy(download = UpdateDownload.IDLE, progress = null, error = e.message ?: appString(R.string.text_couldn_t_download_the_update_try_again_5d009e)) }
        }
    }

    @Suppress("DEPRECATION")
    internal fun validateApk(release: AppRelease, file: File) {
        val asset = requireNotNull(release.apk)
        check(file.isFile && file.length() == asset.size) { appString(R.string.text_the_download_is_incomplete_please_try_again_96c9cd) }
        asset.sha256?.let { expected ->
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    digest.update(buffer, 0, count)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual.equals(expected, ignoreCase = true)) { appString(R.string.text_the_download_could_not_be_verified_please_try_again_95c71d) }
        }
        val manager = context.packageManager
        val candidate = manager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
            ?: error(appString(R.string.text_the_download_isn_t_a_valid_app_update_d50721))
        val installed = manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        check(candidate.packageName == context.packageName && candidate.signatures?.isNotEmpty() == true &&
            candidate.signatures?.toSet() == installed.signatures?.toSet()) {
            appString(R.string.text_this_update_doesn_t_match_the_installed_app_s_signing_key_install_5af2e9)
        }
        check(AppVersion.parse(candidate.versionName.orEmpty()) == release.version && candidate.versionCode > installed.versionCode) {
            appString(R.string.text_this_release_s_apk_has_incompatible_version_information_please_ch_71cb07)
        }
    }

    private fun clearDownload() {
        val id = prefs.getLong("download_id", -1)
        if (id != -1L) runCatching { downloads.remove(id) }
        prefs.edit().clear().commit()
        apkFile.delete()
        checkedApk.delete()
    }
}

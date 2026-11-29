package com.aurora.music.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.aurora.music.AuroraApplication
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class PlaylistDownloadJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = scope.launch {
            val retry = try {
                withTimeoutOrNull(8 * 60_000L) {
                    // A cold job can arrive while the application is still building its container.
                    withContext(Dispatchers.IO) { (application as AuroraApplication).container.runPlaylistDownloadJob() }
                } == null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLog.w("PlaylistDownloadJob", "Could not sync playlists", failure)
                true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        internal const val ID = 19431

        internal fun update(context: Context, networkType: Int?) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val existing = scheduler.getPendingJob(ID)
            // Replacing an identical job on a cold start would stop the job that just woke the app.
            if (existing?.networkType == networkType) return
            if (networkType == null) {
                scheduler.cancel(ID)
                return
            }
            val job = JobInfo.Builder(ID, ComponentName(context, PlaylistDownloadJob::class.java))
                .setRequiredNetworkType(networkType)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .setPeriodic(15 * 60_000L)
                .build()
            if (scheduler.schedule(job) == JobScheduler.RESULT_FAILURE) {
                AppLog.w("PlaylistDownloadJob", "Android could not schedule playlist downloads")
            }
        }
    }
}

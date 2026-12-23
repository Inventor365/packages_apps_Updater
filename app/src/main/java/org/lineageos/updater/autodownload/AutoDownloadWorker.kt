package org.lineageos.updater.autodownload

import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.lineageos.updater.UpdaterApplication
import org.lineageos.updater.controller.UpdaterController
import org.lineageos.updater.controller.UpdaterService
import org.lineageos.updater.data.Update
import org.lineageos.updater.data.UpdateStatus
import org.lineageos.updater.misc.Utils
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toJavaDuration

class AutoDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    private val application = applicationContext as UpdaterApplication

    override suspend fun doWork(): Result {
        if (!application.userPreferencesRepository.isAutoDownloadAllowed()) return Result.success()

        val state = application.appStateRepository.getAutoDownloadState()
        val targetId = state.targetId ?: return Result.success()
        if (targetId == state.dismissedId) return Result.success()
        if (!application.networkMonitor.currentNetworkState.isUnmeteredWifi) return Result.retry()

        val updates = application.updatesRepository.observeLocalUpdates().first()
        val target = updates.find { it.downloadId == targetId }
            ?.takeIf { AutoDownloadManager.isEligible(it) }
            ?: return Result.success()

        val controller = UpdaterController.getInstance(applicationContext)
        withContext(Dispatchers.IO) { controller.awaitReady() }

        return withContext(Dispatchers.Main) {
            startDownload(controller, updates, target, isOwned = state.activeId == targetId)
        }
    }

    private suspend fun startDownload(
        controller: UpdaterController,
        updates: List<Update>,
        target: Update,
        isOwned: Boolean,
    ): Result {
        val downloadId = target.downloadId
        controller.addUpdate(target, true)
        controller.setUpdatesAvailableOnline(
            updates.map { it.downloadId }.filter { it != Update.LOCAL_ID },
            false,
        )

        val update = controller.getUpdate(downloadId) ?: return Result.success()
        val isPaused =
            update.status == UpdateStatus.PAUSED || update.status == UpdateStatus.PAUSED_ERROR
        val isHandled = controller.isDownloading(downloadId) ||
                controller.isVerifyingUpdate(downloadId) ||
                updates.any { controller.isWaitingForReboot(it.downloadId) } ||
                update.status.persistentStatus == UpdateStatus.VERIFIED.persistentStatus ||
                (isPaused && !isOwned)
        if (isHandled) return Result.success()
        if (controller.isBusy) return Result.retry()

        val remainingBytes = (update.fileSize - (update.file?.length() ?: 0L)).coerceAtLeast(0L)
        val usableBytes = Utils.getDownloadPath(applicationContext).usableSpace
        if (usableBytes < remainingBytes + MIN_FREE_BYTES) {
            Log.w(TAG, "Not enough free space to download ${update.name}")
            return Result.success()
        }

        application.appStateRepository.setAutoDownloadActive(downloadId)
        return try {
            UpdaterService.startAutoDownload(applicationContext, downloadId)
            Result.success()
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Could not start the download service", e)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "AutoDownloadWorker"
        private const val WORK_NAME = "auto_download"
        private const val MIN_FREE_BYTES = 1024L * 1024 * 1024

        private val constraints = Constraints.Builder()
            .setRequiredNetworkRequest(
                NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    .build(),
                NetworkType.UNMETERED,
            )
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()

        fun enqueue(context: Context, delay: Duration = Duration.ZERO) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<AutoDownloadWorker>()
                    .setConstraints(constraints)
                    .setInitialDelay(delay.toJavaDuration())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5.minutes.toJavaDuration())
                    .build(),
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}

package org.lineageos.updater.autodownload

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.lineageos.updater.controller.UpdaterController
import org.lineageos.updater.data.AppStateRepository
import org.lineageos.updater.data.Update
import org.lineageos.updater.data.UpdateStatus
import org.lineageos.updater.data.UserPreferencesRepository
import org.lineageos.updater.deviceinfo.DeviceInfoUtils
import org.lineageos.updater.util.InstallUtils
import org.lineageos.updater.util.NetworkMonitor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class AutoDownloadManager(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
    private val networkMonitor: NetworkMonitor,
    private val appStateRepository: AppStateRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
) {
    private var monitorJob: Job? = null
    private var monitoredId: String? = null
    private var waitingForWifiId: String? = null

    @Volatile
    private var failureCount = 0

    suspend fun onUpdatesFetched(updates: List<Update>) {
        failureCount = 0
        val target = updates.filter { isEligible(it) }.maxByOrNull { it.timestamp }
        appStateRepository.setAutoDownloadTarget(target?.downloadId)
        if (target != null) schedule() else AutoDownloadWorker.cancel(context)
    }

    fun scheduleIfAllowed() {
        coroutineScope.launch { schedule() }
    }

    fun onDownloadStarted(downloadId: String, controller: UpdaterController) {
        stopMonitoring()
        monitoredId = downloadId
        monitorJob = coroutineScope.launch {
            networkMonitor.networkStateUpdates.first { !it.isUnmeteredWifi }
            failureCount = 0
            waitingForWifiId = downloadId
            if (controller.isDownloading(downloadId)) {
                controller.pauseDownload(downloadId)
            } else {
                controller.pauseFailedDownload(downloadId)
            }
            schedule()
        }
    }

    fun onStatusChanged(update: Update) {
        val downloadId = update.downloadId
        when (update.status) {
            UpdateStatus.VERIFIED -> {
                stopMonitoring(downloadId)
                coroutineScope.launch { appStateRepository.releaseAutoDownload(downloadId) }
            }

            UpdateStatus.VERIFICATION_FAILED -> {
                stopMonitoring(downloadId)
                coroutineScope.launch { appStateRepository.dismissAutoDownload(downloadId) }
            }

            UpdateStatus.PAUSED_ERROR -> coroutineScope.launch {
                val isOwned = appStateRepository.getAutoDownloadState().activeId == downloadId
                if (isOwned && !isWaitingForWifi(downloadId) && ++failureCount <= MAX_RETRIES) {
                    schedule(RETRY_DELAY)
                }
            }

            else -> Unit
        }
    }

    fun onUserStarted(downloadId: String) {
        stopMonitoring(downloadId)
        coroutineScope.launch { appStateRepository.releaseAutoDownload(downloadId) }
    }

    fun onUserStopped(downloadId: String) {
        stopMonitoring(downloadId)
        coroutineScope.launch { appStateRepository.dismissAutoDownload(downloadId) }
    }

    fun isWaitingForWifi(downloadId: String) = waitingForWifiId == downloadId

    private suspend fun schedule(delay: Duration = Duration.ZERO) {
        if (userPreferencesRepository.isAutoDownloadAllowed()) {
            AutoDownloadWorker.enqueue(context, delay)
        }
    }

    private fun stopMonitoring(downloadId: String) {
        if (waitingForWifiId == downloadId) waitingForWifiId = null
        if (monitoredId == downloadId) stopMonitoring()
    }

    private fun stopMonitoring() {
        monitorJob?.cancel()
        monitorJob = null
        monitoredId = null
        waitingForWifiId = null
    }

    companion object {
        private val RETRY_DELAY = 15.minutes
        private const val MAX_RETRIES = 5

        fun isEligible(update: Update) =
            update.downloadUrl != null &&
                    update.timestamp > DeviceInfoUtils.buildDateTimestamp &&
                    InstallUtils.canInstall(update)
    }
}

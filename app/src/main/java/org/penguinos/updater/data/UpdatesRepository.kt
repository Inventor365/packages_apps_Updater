/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import org.penguinos.updater.data.source.local.UpdatesLocalDataSource
import org.penguinos.updater.data.source.network.UpdatesNetworkDataSource
import org.penguinos.updater.data.source.network.toUpdate
import org.penguinos.updater.deviceinfo.DeviceInfoUtils
import org.penguinos.updater.notifications.NotificationHelper
import org.penguinos.updater.util.NetworkMonitor
import org.penguinos.updater.util.VersionUtils
import java.io.IOException

private const val TAG = "UpdatesRepository"
private val STRICT_CHANNELS = setOf("stable", "official", "beta")
class UpdatesRepository(
    private val networkMonitor: NetworkMonitor,
    private val notificationHelper: NotificationHelper,
    private val networkDataSource: UpdatesNetworkDataSource,
    private val localDataSource: UpdatesLocalDataSource,
    private val blockedIncrementalIds: () -> Set<String> = { emptySet() },
) {
    fun observeLocalUpdates(): Flow<List<Update>> = localDataSource.observeUpdates()

    /**
     * Fetches available updates from the server, syncs the local database, and posts a
     * notification if new updates are found. Callers observe [observeLocalUpdates] for results —
     * Room only emits when the stored data actually changes.
     *
     * @return the timestamp of the fetch, or null if skipped due to no network.
     * @throws IOException on network or HTTP errors.
     * @throws SerializationException if the response cannot be parsed.
     */
    suspend fun fetchUpdates(): Long? {
        if (!networkMonitor.currentNetworkState.isOnline) return null

        val networkUpdates = withContext(Dispatchers.IO) {
            val currentIncremental = DeviceInfoUtils.buildVersionIncremental
            val blocked = blockedIncrementalIds()
            networkDataSource.fetchUpdates()
                .mapNotNull {
                    it.toUpdate(
                        currentIncremental = currentIncremental,
                        blockedIds = blocked,
                        fallbackSdkLevel = DeviceInfoUtils.sdkLevel,
                    )
                }
                .filter { filterUpdates(it) }
        }

        if (networkUpdates.isEmpty()) return System.currentTimeMillis()

        val networkIds = networkUpdates.map { it.downloadId }.toSet()

        val localUpdates = withContext(Dispatchers.IO) {
            localDataSource.getUpdates()
        }.associateBy { it.downloadId }

        if (localUpdates.isNotEmpty() && networkUpdates.any { it.downloadId !in localUpdates }) {
            notificationHelper.showNewUpdatesNotification()
        }

        withContext(Dispatchers.IO) {
            // Upsert server metadata only. Status and path belong to UpdaterController, which
            // may be writing them right now (a download starting or finishing); a whole-row
            // replace here would race with it and could drop the path of a downloaded package.
            // Room's observeUpdates() Flow will emit automatically if anything changed.
            networkUpdates.forEach { localDataSource.upsertServerMetadata(it) }

            // Delete temp files and DB entries for updates no longer advertised by the server.
            localUpdates.values.filter {
                it.downloadId !in networkIds && it.downloadId != Update.LOCAL_ID &&
                        it.downloadUrl != null
            }.forEach {
                it.file?.delete()
                localDataSource.removeUpdate(it.downloadId)
            }
        }

        return System.currentTimeMillis()
    }

    private fun filterUpdates(update: Update): Boolean {
        val updateType = update.type?.lowercase()
        val deviceType = DeviceInfoUtils.releaseType.lowercase()
        if (updateType in STRICT_CHANNELS && deviceType in STRICT_CHANNELS &&
                updateType != deviceType) {
            Log.d(TAG, "${update.name} has channel type ${update.type} (device is ${DeviceInfoUtils.releaseType})")
            return false
        }

        if (DeviceInfoUtils.isDowngradingAllowed) {
            return true
        }

        val currentVersion = DeviceInfoUtils.buildVersion
        val currentTimestamp = DeviceInfoUtils.buildDateTimestamp

        val hasCurrentVersion = currentVersion.isNotBlank()
        val hasUpdateVersion = update.version.isNotBlank()

        val isNewerVer = hasCurrentVersion && hasUpdateVersion &&
                VersionUtils.isNewer(update.version, currentVersion)
        val isOlderVer = hasCurrentVersion && hasUpdateVersion &&
                VersionUtils.isOlder(update.version, currentVersion)
        val isSameVer = hasCurrentVersion && hasUpdateVersion &&
                VersionUtils.isSame(update.version, currentVersion)

        val hasCurrentTime = currentTimestamp > 0
        val hasUpdateTime = update.timestamp > 0

        val isNewerTime = hasCurrentTime && hasUpdateTime && update.timestamp > currentTimestamp
        val isOlderTime = hasCurrentTime && hasUpdateTime && update.timestamp < currentTimestamp
        val isSameTime = hasCurrentTime && hasUpdateTime && update.timestamp == currentTimestamp

        if (isSameVer && isSameTime) {
            Log.d(TAG, "${update.name} is the current build (version=$currentVersion, timestamp=$currentTimestamp)")
            return false
        }

        if (isNewerVer) {
            Log.d(TAG, "${update.name} is a newer version: ${update.version} > $currentVersion")
            return true
        }

        if (isNewerTime) {
            Log.d(TAG, "${update.name} has newer timestamp: ${update.timestamp} > $currentTimestamp")
            return true
        }

        if (isOlderVer && !isNewerTime) {
            Log.d(TAG, "${update.name} has older version ${update.version} < $currentVersion")
            return false
        }

        if (isOlderTime && !isNewerVer) {
            Log.d(TAG, "${update.name} has older timestamp ${update.timestamp} < $currentTimestamp")
            return false
        }

        if (update.osSdkLevel in 1 until DeviceInfoUtils.sdkLevel && !isNewerVer && !isNewerTime) {
            Log.d(TAG, "${update.name} is older than current Android version")
            return false
        }

        if (isSameVer && !hasUpdateTime) {
            Log.d(TAG, "${update.name} matches current version $currentVersion")
            return false
        }

        if (isSameTime && !hasUpdateVersion) {
            Log.d(TAG, "${update.name} matches current timestamp $currentTimestamp")
            return false
        }

        return true
    }
}

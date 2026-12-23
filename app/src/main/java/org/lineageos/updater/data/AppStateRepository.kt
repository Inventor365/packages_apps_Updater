/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.updater.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.lineageos.updater.deviceinfo.DeviceInfoUtils
import kotlin.time.Duration.Companion.seconds

private const val APP_STATE_DATASTORE_NAME = "app_state"

private val Context.appStatePreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = APP_STATE_DATASTORE_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler {
        emptyPreferences()
    },
)

private object AppStatePreferencesKeys {
    val LAST_CHECKED_TIMESTAMP = longPreferencesKey("last_checked_timestamp")
    val AUTO_DOWNLOAD_TARGET_ID = stringPreferencesKey("auto_download_target_id")
    val AUTO_DOWNLOAD_ACTIVE_ID = stringPreferencesKey("auto_download_active_id")
    val AUTO_DOWNLOAD_DISMISSED_ID = stringPreferencesKey("auto_download_dismissed_id")
}

data class AutoDownloadState(
    val targetId: String?,
    val activeId: String?,
    val dismissedId: String?,
)

class AppStateRepository(context: Context) {
    private val appState = context.applicationContext.appStatePreferencesDataStore

    val lastCheckedTimestampFlow: Flow<Long> = appState.data.map { preferences ->
        preferences[AppStatePreferencesKeys.LAST_CHECKED_TIMESTAMP]
            ?: DeviceInfoUtils.buildDateTimestamp.seconds.inWholeMilliseconds
    }

    suspend fun setLastCheckedTimestamp(timestamp: Long) {
        appState.edit { preferences ->
            preferences[AppStatePreferencesKeys.LAST_CHECKED_TIMESTAMP] = timestamp
        }
    }

    suspend fun getAutoDownloadState(): AutoDownloadState {
        val preferences = appState.data.first()
        return AutoDownloadState(
            targetId = preferences[AppStatePreferencesKeys.AUTO_DOWNLOAD_TARGET_ID],
            activeId = preferences[AppStatePreferencesKeys.AUTO_DOWNLOAD_ACTIVE_ID],
            dismissedId = preferences[AppStatePreferencesKeys.AUTO_DOWNLOAD_DISMISSED_ID],
        )
    }

    suspend fun setAutoDownloadTarget(downloadId: String?) {
        appState.edit { preferences ->
            if (downloadId != null) {
                preferences[AppStatePreferencesKeys.AUTO_DOWNLOAD_TARGET_ID] = downloadId
            } else {
                preferences.remove(AppStatePreferencesKeys.AUTO_DOWNLOAD_TARGET_ID)
            }
        }
    }

    suspend fun setAutoDownloadActive(downloadId: String) {
        appState.edit { preferences ->
            preferences[AppStatePreferencesKeys.AUTO_DOWNLOAD_ACTIVE_ID] = downloadId
        }
    }

    suspend fun releaseAutoDownload(downloadId: String) {
        appState.edit { preferences ->
            preferences.removeIfEqual(AppStatePreferencesKeys.AUTO_DOWNLOAD_ACTIVE_ID, downloadId)
            preferences.removeIfEqual(
                AppStatePreferencesKeys.AUTO_DOWNLOAD_DISMISSED_ID,
                downloadId,
            )
        }
    }

    suspend fun dismissAutoDownload(downloadId: String) {
        appState.edit { preferences ->
            preferences.removeIfEqual(AppStatePreferencesKeys.AUTO_DOWNLOAD_ACTIVE_ID, downloadId)
            if (preferences[AppStatePreferencesKeys.AUTO_DOWNLOAD_TARGET_ID] == downloadId) {
                preferences[AppStatePreferencesKeys.AUTO_DOWNLOAD_DISMISSED_ID] = downloadId
            }
        }
    }

    private fun MutablePreferences.removeIfEqual(key: Preferences.Key<String>, value: String) {
        if (this[key] == value) remove(key)
    }
}

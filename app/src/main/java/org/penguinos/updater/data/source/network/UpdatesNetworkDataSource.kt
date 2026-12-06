/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.penguinos.updater.data.source.network

import android.content.Context
import android.os.SystemProperties
import android.util.Log
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.penguinos.updater.R
import org.penguinos.updater.deviceinfo.DeviceInfoUtils
import org.penguinos.updater.util.UpdateParser
import java.io.IOException
import java.util.concurrent.TimeUnit

class UpdatesNetworkDataSource(private val context: Context) {
    private val serverUrl: String
        get() {
            var base = SystemProperties.get("penguin.updater.uri")
            if (base.isEmpty()) {
                base = SystemProperties.get("lineage.updater.uri")
            }
            if (base.isEmpty()) {
                base = context.getString(R.string.updater_server_url)
            }
            base = base.trim()
            require(base.startsWith("https://") || base.startsWith("http://")) {
                "Update server URL must use HTTP/HTTPS: $base"
            }
            return base
                .replace("{device}", DeviceInfoUtils.device)
                .replace("{type}", DeviceInfoUtils.releaseType.lowercase())
                .replace("{incr}", DeviceInfoUtils.buildVersionIncremental)
        }

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    fun fetchUpdates(): List<NetworkUpdate> {
        val targetUrl = UpdateParser.prepareTargetUrl(serverUrl)
        Log.d(TAG, "Fetching updates from: $targetUrl")

        val request = Request.Builder()
            .url(targetUrl)
            .cacheControl(CacheControl.Builder().noCache().noStore().build())
            .header("Cache-Control", "no-cache, no-store, max-age=0")
            .header("Pragma", "no-cache")
            .header("User-Agent", "PenguinOSUpdater/1.0 (Android ${DeviceInfoUtils.androidVersion}; ${DeviceInfoUtils.device})")
            .build()

        val responseBody = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Unexpected HTTP status: ${response.code} for URL: $targetUrl")
            }

            response.body?.string() ?: throw IOException("Empty response body from $targetUrl")
        }

        val trimmed = responseBody.trim()
        if (!trimmed.startsWith("[") && !trimmed.startsWith("{")) {
            throw IOException("Unexpected non-JSON update feed from $targetUrl")
        }

        val updates = UpdateParser.parseUpdates(trimmed)
        Log.d(TAG, "Parsed ${updates.size} updates from response")
        return updates
    }

    companion object {
        private const val TAG = "UpdatesNetworkDataSource"
    }
}

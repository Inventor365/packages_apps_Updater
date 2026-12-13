/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package net.pixelos.ota.data.source.network

import android.content.Context
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import net.pixelos.ota.R
import net.pixelos.ota.deviceinfo.DeviceInfoUtils
import java.io.IOException
import java.util.concurrent.TimeUnit

class UpdatesNetworkDataSource(private val context: Context) {
    private val serverUrl: String
        get() {
            val base = context.getString(R.string.updater_server_url)
            require(base.startsWith("https://")) {
                "Update server URL must use HTTPS: $base"
            }
            require(DeviceInfoUtils.device.isNotBlank()) {
                "Missing ro.custom.device"
            }
            return base
                .replace("{device}", DeviceInfoUtils.device)
                .replace("{branch}", DeviceInfoUtils.otaBranch)
        }

    private val client = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun fetchUpdates(): List<NetworkUpdate> {
        val request = Request.Builder()
            .url(serverUrl)
            .header("Accept", "application/json")
            .build()

        val responseBody = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Unexpected HTTP status: ${response.code}")
            }

            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.contains("text/html")) {
                throw IOException("Unexpected HTML response from update server")
            }

            val body = response.body ?: throw IOException("Empty response body")
            val contentLength = body.contentLength()
            if (contentLength > MAX_RESPONSE_BYTES) {
                throw IOException("Update response is too large: $contentLength bytes")
            }
            val source = body.source()
            val hasMore = source.request(MAX_RESPONSE_BYTES + 1)
            if (hasMore) {
                throw IOException("Update response exceeds $MAX_RESPONSE_BYTES bytes")
            }
            source.buffer.readByteArray().decodeToString().trim()
        }

        if (!responseBody.startsWith("[") && !responseBody.startsWith("{")) {
            throw IOException("Update feed is not valid JSON")
        }

        return Json.decodeFromString<List<NetworkUpdate>>(responseBody).onEach { it.validate() }
    }


    private companion object {
        const val MAX_RESPONSE_BYTES = 1024L * 1024L
    }
}

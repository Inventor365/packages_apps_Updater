/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.download

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.TimeUnit

class SingleRangeHttpFetcher(private val url: String) {

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    @Throws(IOException::class)
    fun download(offset: Long, size: Long): ByteArray = try {
        val endOffset = offset + size - 1
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=$offset-$endOffset")
            .header("Accept-Encoding", "identity")
            .header("User-Agent", "PenguinOSUpdater/1.0")
            .build()

        client.newCall(request).execute().use { response ->
            if (response.code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException(
                    "Server does not support range requests: expected HTTP 206, " +
                            "got ${response.code} for $url",
                )
            }
            val contentType = response.header("Content-Type")?.lowercase().orEmpty()
            if (contentType.startsWith("text/html")) {
                throw IOException("Server returned HTML instead of binary data for $url")
            }

            val contentRange = response.header("Content-Range")
                ?: throw IOException("Missing Content-Range header for $url")
            val expectedContentRangePrefix = "bytes $offset-$endOffset/"
            if (!contentRange.startsWith(expectedContentRangePrefix)) {
                throw IOException(
                    "Unexpected Content-Range for $url: expected " +
                            "$expectedContentRangePrefix*, got $contentRange",
                )
            }

            response.body!!.source().readByteArray(size)
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to download range offset=$offset size=$size", e)
        throw e
    }

    companion object {
        private const val TAG = "SingleRangeHttpFetcher"
    }
}

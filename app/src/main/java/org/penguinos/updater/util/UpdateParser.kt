/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.util

import org.json.JSONArray
import org.json.JSONObject
import org.penguinos.updater.data.source.network.NetworkUpdate
import org.penguinos.updater.data.source.network.NetworkUpdateFile

object UpdateParser {

    fun parseUpdates(jsonString: String): List<NetworkUpdate> {
        val trimmed = jsonString.trim()
        if (trimmed.isEmpty()) return emptyList()

        return try {
            if (trimmed.startsWith("[")) {
                parseArray(JSONArray(trimmed))
            } else if (trimmed.startsWith("{")) {
                val obj = JSONObject(trimmed)
                when {
                    obj.has("response") -> {
                        val resp = obj.optJSONArray("response")
                        if (resp != null) parseArray(resp) else emptyList()
                    }
                    obj.has("updates") -> {
                        val upds = obj.optJSONArray("updates")
                        if (upds != null) parseArray(upds) else emptyList()
                    }
                    obj.has("result") -> {
                        val res = obj.optJSONArray("result")
                        if (res != null) parseArray(res) else emptyList()
                    }
                    obj.has("data") -> {
                        val data = obj.optJSONArray("data")
                        if (data != null) parseArray(data) else emptyList()
                    }
                    obj.has("files") || obj.has("filename") || obj.has("download") || obj.has("url") -> {
                        listOfNotNull(parseUpdateObject(obj))
                    }
                    else -> emptyList()
                }
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseArray(array: JSONArray): List<NetworkUpdate> {
        val list = mutableListOf<NetworkUpdate>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            parseUpdateObject(obj)?.let { list.add(it) }
        }
        return list
    }

    private fun parseUpdateObject(obj: JSONObject): NetworkUpdate? {
        val datetime = when {
            obj.has("datetime") -> obj.optLong("datetime", 0L)
            else -> obj.optLong("timestamp", 0L)
        }
        val type = when {
            obj.has("type") -> obj.optString("type").trim()
            else -> obj.optString("buildtype").trim()
        }
        val rawVersion = obj.optString("version").trim()

        val filesArray = obj.optJSONArray("files")
        val files = if (filesArray != null) {
            val parsed = mutableListOf<NetworkUpdateFile>()
            for (i in 0 until filesArray.length()) {
                val fileObj = filesArray.optJSONObject(i) ?: continue
                parseFileObject(fileObj)?.let { parsed.add(it) }
            }
            parsed
        } else {
            listOfNotNull(parseFileObject(obj))
        }

        if (files.isEmpty()) {
            return null
        }

        val version = rawVersion.ifBlank {
            files.firstOrNull()?.filename?.let { VersionUtils.extractVersionFromFilename(it) } ?: ""
        }

        return NetworkUpdate(
            datetime = datetime,
            files = files,
            type = type,
            version = version,
        )
    }

    private fun parseFileObject(obj: JSONObject): NetworkUpdateFile? {
        val filename = obj.optString("filename").trim()
        val url = (if (obj.has("url")) obj.optString("url") else obj.optString("download")).trim()
        val sha256 = obj.optString("sha256").trim()
        val md5 = obj.optString("md5").trim().takeIf { it.isNotEmpty() }
        val id = obj.optString("id").trim().takeIf { it.isNotEmpty() }
        val size = obj.optLong("size", 0L)
        val incrementalFrom = obj.optString("incremental_from").trim().takeIf { it.isNotEmpty() }
        val osPatchLevel = obj.optString("os_patch_level").trim().takeIf { it.isNotEmpty() }
        val osSdkLevel = if (obj.has("os_sdk_level")) {
            obj.optInt("os_sdk_level", 0).takeIf { it > 0 }
        } else {
            null
        }
        val otaPropertyFiles = obj.optString("ota_property_files").trim().takeIf { it.isNotEmpty() }

        if (filename.isBlank() && url.isBlank() && sha256.isBlank() && md5 == null && id == null) {
            return null
        }

        return NetworkUpdateFile(
            filename = filename,
            incrementalFrom = incrementalFrom,
            osPatchLevel = osPatchLevel,
            osSdkLevel = osSdkLevel,
            otaPropertyFiles = otaPropertyFiles,
            sha256 = sha256,
            size = size,
            url = url,
            md5 = md5,
            id = id,
        )
    }

    fun prepareTargetUrl(rawUrl: String): String {
        var url = rawUrl.trim()
        if (url.startsWith("https://github.com/") || url.startsWith("http://github.com/")) {
            url = url
                .replace("github.com/", "raw.githubusercontent.com/")
                .replace("/blob/", "/")
                .replace("/raw/", "/")
        }

        if (url.contains("raw.githubusercontent.com")) {
            val separator = if (url.contains("?")) "&" else "?"
            if (!url.contains("_nocache") && !url.contains("_t=")) {
                url += "${separator}_nocache=${System.currentTimeMillis()}"
            }
        }
        return url
    }
}

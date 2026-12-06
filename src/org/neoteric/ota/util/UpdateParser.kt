/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.neoteric.ota.util

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.neoteric.ota.model.Update

object UpdateParser {

    @JvmStatic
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

    @JvmStatic
    fun parseUpdates(jsonString: String): List<Update> {
        val trimmed = jsonString.trim()
        if (trimmed.isEmpty()) return emptyList()

        return try {
            when {
                trimmed.startsWith("[") -> parseArray(JSONArray(trimmed))
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    when {
                        obj.has("response") -> obj.optJSONArray("response")?.let(::parseArray).orEmpty()
                        obj.has("updates") -> obj.optJSONArray("updates")?.let(::parseArray).orEmpty()
                        obj.has("result") -> obj.optJSONArray("result")?.let(::parseArray).orEmpty()
                        obj.has("data") -> obj.optJSONArray("data")?.let(::parseArray).orEmpty()
                        obj.has("filename") || obj.has("url") || obj.has("download") ->
                            listOfNotNull(parseObject(obj))
                        else -> emptyList()
                    }
                }
                else -> emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseArray(array: JSONArray): List<Update> {
        val list = mutableListOf<Update>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            parseObject(obj)?.let { list.add(it) }
        }
        return list
    }

    private fun optLongFlexible(obj: JSONObject, vararg keys: String): Long {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val raw = obj.opt(key)
            when (raw) {
                is Number -> return raw.toLong()
                is String -> raw.trim().toLongOrNull()?.let { return it }
            }
        }
        return 0L
    }

    private fun optIntFlexible(obj: JSONObject, vararg keys: String): Int {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val raw = obj.opt(key)
            when (raw) {
                is Number -> return raw.toInt()
                is String -> raw.trim().toIntOrNull()?.let { return it }
            }
        }
        return 0
    }

    private fun optNonBlank(obj: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val v = obj.optString(key, "").trim()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                return v
            }
        }
        return null
    }

    private fun parseObject(obj: JSONObject): Update? {
        val downloadUrl = optNonBlank(obj, "url", "download") ?: ""
        var filename = optNonBlank(obj, "filename") ?: ""
        if (filename.isEmpty() && downloadUrl.isNotEmpty()) {
            val path = Uri.parse(downloadUrl).lastPathSegment
            filename = if (path == "download") {
                val segments = Uri.parse(downloadUrl).pathSegments
                if (segments.size >= 2) segments[segments.size - 2] else ""
            } else {
                path.orEmpty()
            }
        }

        val timestamp = optLongFlexible(obj, "date", "timestamp", "datetime")
        val fileSize = optLongFlexible(obj, "filesize", "size")
        val version = optNonBlank(obj, "version") ?: ""
        val md5 = optNonBlank(obj, "md5") ?: ""
        val sha256 = optNonBlank(obj, "sha256") ?: ""
        val id = optNonBlank(obj, "id")
            ?: sha256.takeIf { it.isNotEmpty() }
            ?: md5.takeIf { it.isNotEmpty() }
            ?: "${filename}_${timestamp}"

        if (filename.isEmpty() && downloadUrl.isEmpty()) {
            return null
        }

        val update = Update()
        update.setTimestamp(timestamp)
        update.setName(filename)
        update.setDownloadId(id)
        update.setFileSize(fileSize)
        update.setDownloadUrl(downloadUrl)
        update.setVersion(version)
        update.setHash(md5)
        update.setSha256(sha256)
        update.setOsPatchLevel(optNonBlank(obj, "os_patch_level"))
        update.setOsSdkLevel(optIntFlexible(obj, "os_sdk_level"))
        update.setMaintainer(optNonBlank(obj, "maintainer"))
        update.setTelegram(optNonBlank(obj, "telegram", "group"))
        update.setDonate(optNonBlank(obj, "paypal", "donate"))
        update.setForum(optNonBlank(obj, "forum"))
        update.setChangelogUrl(optNonBlank(obj, "changelog_url", "changelog"))
        return update
    }
}

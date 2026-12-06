/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

@file:OptIn(ExperimentalSerializationApi::class)

package org.penguinos.updater.data.source.network

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
import org.penguinos.updater.data.Update
import org.penguinos.updater.util.VersionUtils
import org.penguinos.updater.misc.Constants

// Commented out fields below are available in production, but not needed in runtime.
// If you wish to uncomment any of them, please update the README.md to indicate that.

@Suppress("PROVIDED_RUNTIME_TOO_LOW")
@Serializable
@JsonIgnoreUnknownKeys
data class NetworkUpdate(
    // @SerialName("date") val date: String,
    @SerialName("datetime") val datetime: Long = 0L,
    @SerialName("files") val files: List<NetworkUpdateFile> = emptyList(),
    @SerialName("type") val type: String = "",
    @SerialName("version") val version: String = "",
)

@Suppress("PROVIDED_RUNTIME_TOO_LOW")
@Serializable
@JsonIgnoreUnknownKeys
data class NetworkUpdateFile(
    // @SerialName("date") val date: String? = null,
    // @SerialName("datetime") val datetime: Long? = null,
    @SerialName("filename") val filename: String = "",
    // ro.build.version.incremental of the build this package applies on top of. Absent for a
    // full package.
    @SerialName("incremental_from") val incrementalFrom: String? = null,
    // @SerialName("filepath") val filepath: String,
    @SerialName("os_patch_level") val osPatchLevel: String? = null,
    @SerialName("os_sdk_level") val osSdkLevel: Int? = null,
    @SerialName("ota_property_files") val otaPropertyFiles: String? = null,
    // @SerialName("sha1") val sha1: String,
    @SerialName("sha256") val sha256: String = "",
    @SerialName("size") val size: Long = 0L,
    // @SerialName("type") val type: String? = null,
    @SerialName("url") val url: String = "",
    @SerialName("md5") val md5: String? = null,
    @SerialName("id") val id: String? = null,
)

private data class PackageFileRange(
    val offset: Long,
    val size: Long,
)

private fun String.parsePackageFileRanges(): Map<String, PackageFileRange> =
    split(",").mapNotNull { token ->
        val parts = token.trim().split(":")
        if (parts.size < 3) return@mapNotNull null
        val key = parts[0].trim()
        val offset = parts[1].trim().toLongOrNull() ?: return@mapNotNull null
        val size = parts[2].trim().toLongOrNull() ?: return@mapNotNull null
        if (key.isEmpty()) return@mapNotNull null
        key to PackageFileRange(offset = offset, size = size)
    }.toMap()

/**
 * Picks the package for the running build: an incremental package whose source matches
 * [currentIncremental], or else the full package. Returns null when neither applies.
 * Incremental packages listed in [blockedIds] (by sha256) are skipped.
 */
fun NetworkUpdate.selectFile(
    currentIncremental: String,
    blockedIds: Set<String> = emptySet(),
): NetworkUpdateFile? {
    val incremental = files.firstOrNull {
        it.incrementalFrom != null && currentIncremental.isNotEmpty() &&
            it.incrementalFrom == currentIncremental && it.sha256 !in blockedIds
    }
    return incremental ?: files.firstOrNull { it.incrementalFrom == null }
}

fun NetworkUpdate.toUpdate(
    currentIncremental: String,
    blockedIds: Set<String> = emptySet(),
    fallbackSdkLevel: Int = 0,
): Update? {
    val file = selectFile(currentIncremental, blockedIds) ?: return null
    val packageFileRanges = file.otaPropertyFiles?.parsePackageFileRanges().orEmpty()
    val payloadMetadataRange = packageFileRanges[Constants.AB_PAYLOAD_METADATA_PATH]
    val payloadRange = packageFileRanges[Constants.AB_PAYLOAD_BIN_PATH]
    val payloadPropertiesRange = packageFileRanges[Constants.AB_PAYLOAD_PROPERTIES_PATH]

    val finalDownloadUrl = file.url.trim().takeIf { it.isNotBlank() }
    val finalName = file.filename.ifBlank { "update" }
    val finalVersion = version.ifBlank {
        VersionUtils.extractVersionFromFilename(file.filename) ?: ""
    }
    val finalId = file.sha256.ifBlank {
        file.md5?.ifBlank { null }
            ?: file.id?.ifBlank { null }
            ?: file.filename.ifBlank { finalDownloadUrl?.hashCode()?.toString() ?: "" }
    }

    return Update(
        downloadId = finalId,
        name = finalName,
        timestamp = datetime,
        type = type.ifBlank { null },
        fileSize = file.size,
        downloadUrl = finalDownloadUrl,
        version = finalVersion,
        osPatchLevel = file.osPatchLevel?.takeIf { it.isNotBlank() },
        osSdkLevel = file.osSdkLevel?.takeIf { it > 0 } ?: fallbackSdkLevel,
        payloadMetadataOffset = payloadMetadataRange?.offset,
        payloadMetadataSize = payloadMetadataRange?.size,
        payloadOffset = payloadRange?.offset,
        payloadSize = payloadRange?.size,
        payloadPropertiesOffset = payloadPropertiesRange?.offset,
        payloadPropertiesSize = payloadPropertiesRange?.size,
        isAvailableOnline = true,
        isIncremental = file.incrementalFrom != null,
    )
}

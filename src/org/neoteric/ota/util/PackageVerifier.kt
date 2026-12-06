/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.neoteric.ota.util

import android.os.RecoverySystem
import android.util.Log
import androidx.annotation.StringRes
import org.neoteric.ota.R
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SignatureException

/**
 * Shared verification pipeline for downloaded and imported OTA packages:
 * 1. file existence & expected size
 * 2. zip structure, OTA metadata, and pre-device match
 * 3. SHA-256 and/or MD5 checksum when published by server
 * 4. whole-package signature against /system/etc/security/otacerts.zip
 */
object PackageVerifier {
    private const val TAG = "PackageVerifier"
    private const val MSG_UNTRUSTED_KEY = "signature doesn't match any trusted key"
    private const val MSG_INTERRUPTED = "verification was interrupted"

    enum class Failure(
        @param:StringRes val messageRes: Int,
        val keepsPackage: Boolean = false,
        val isVerification: Boolean = true,
    ) {
        IMPORT_FAILED(R.string.local_update_import_failure, isVerification = false),
        NO_SPACE(R.string.verification_error_space, keepsPackage = true, isVerification = false),
        MISSING(R.string.verification_error_missing),
        INCOMPLETE(R.string.verification_error_incomplete, keepsPackage = true),
        CORRUPT(R.string.verification_error_corrupt),
        WRONG_DEVICE(R.string.verification_error_wrong_device),
        HASH_MISMATCH(R.string.verification_error_hash),
        UNTRUSTED_KEY(R.string.verification_error_untrusted_key),
        BAD_SIGNATURE(R.string.verification_error_signature),
        INTERRUPTED(R.string.verification_error_interrupted, keepsPackage = true),
    }

    data class Result(val failure: Failure?, val detail: String) {
        val isVerified: Boolean
            get() = failure == null
    }

    @JvmStatic
    @JvmOverloads
    fun verify(
        file: File?,
        expectedSize: Long,
        expectedSha256: String?,
        expectedMd5: String?,
        checkSignature: Boolean,
        devices: Collection<String>? = null,
    ): Result {
        if (file == null || !file.isFile) {
            return fail(Failure.MISSING, "no package at $file")
        }

        val actualSize = file.length()
        Log.i(
            TAG,
            "Verifying $file: size=$actualSize expectedSize=$expectedSize " +
                "sha256=${expectedSha256 ?: "<none>"} md5=${expectedMd5 ?: "<none>"} " +
                "checkSignature=$checkSignature"
        )
        if (expectedSize > 0 && actualSize < expectedSize) {
            return fail(Failure.INCOMPLETE, "$actualSize of $expectedSize bytes")
        }
        if (expectedSize > 0 && actualSize > expectedSize) {
            return fail(Failure.CORRUPT, "$actualSize bytes, expected $expectedSize")
        }

        val metadata = try {
            OtaMetadataParser(file)
        } catch (e: IOException) {
            return fail(Failure.CORRUPT, e.message ?: "invalid OTA package", e)
        }

        if (devices != null && metadata.preDevices.isNotEmpty() &&
                metadata.preDevices.none { it in devices }) {
            return fail(Failure.WRONG_DEVICE, "built for ${metadata.preDevices}, this is $devices")
        }

        val sha256 = expectedSha256?.trim()?.takeIf { it.length == 64 }
        if (sha256 != null) {
            val actualSha256 = calculateHash(file, "SHA-256")
                ?: return fail(Failure.CORRUPT, "could not read package")
            if (!actualSha256.equals(sha256, ignoreCase = true)) {
                return fail(Failure.HASH_MISMATCH, "SHA-256 expected $sha256, got $actualSha256")
            }
        }

        val md5 = expectedMd5?.trim()?.takeIf { it.length == 32 }
        if (md5 != null) {
            val actualMd5 = calculateHash(file, "MD5")
                ?: return fail(Failure.CORRUPT, "could not read package")
            if (!actualMd5.equals(md5, ignoreCase = true)) {
                return fail(Failure.HASH_MISMATCH, "MD5 expected $md5, got $actualMd5")
            }
        }

        if (checkSignature) {
            try {
                RecoverySystem.verifyPackage(file, null, null)
            } catch (e: SignatureException) {
                val failure = when (e.message) {
                    MSG_UNTRUSTED_KEY -> Failure.UNTRUSTED_KEY
                    MSG_INTERRUPTED -> Failure.INTERRUPTED
                    else -> Failure.BAD_SIGNATURE
                }
                return fail(failure, e.message ?: "signature verification failed", e)
            } catch (e: GeneralSecurityException) {
                return fail(Failure.BAD_SIGNATURE, e.message ?: "signature verification failed", e)
            } catch (e: IOException) {
                return fail(Failure.CORRUPT, e.message ?: "could not read package signature", e)
            }
        }

        Log.i(TAG, "Package verified: $file")
        return Result(null, "verified")
    }

    @JvmStatic
    fun calculateHash(file: File, algorithm: String): String? = try {
        val digest = MessageDigest.getInstance(algorithm)
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(65536)
            var bytesRead: Int
            while (fis.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to compute $algorithm hash for $file", e)
        null
    }

    private fun fail(failure: Failure, detail: String, cause: Exception? = null): Result {
        Log.e(TAG, "Verification failed: $failure ($detail)", cause)
        return Result(failure, detail)
    }
}

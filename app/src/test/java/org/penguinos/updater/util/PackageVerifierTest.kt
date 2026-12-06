/*
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.penguinos.updater.data.Update
import org.penguinos.updater.util.PackageVerifier.Failure
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackageVerifierTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val abMetadata = """
        ota-type=AB
        post-timestamp=1796548064
        post-sdk-level=37
        post-security-patch-level=2026-11-05
    """.trimIndent()

    private fun otaZip(
        metadata: String? = abMetadata,
        entries: List<String> = listOf("payload.bin", "payload_properties.txt"),
    ): File {
        val file = tmp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            if (metadata != null) {
                zip.putNextEntry(ZipEntry("META-INF/com/android/metadata"))
                zip.write(metadata.toByteArray())
                zip.closeEntry()
            }
            for (name in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun verify(
        file: File?,
        expectedSize: Long = 0,
        expectedSha256: String? = null,
        devices: Collection<String>? = null,
    ) = PackageVerifier.verify(
        file, expectedSize, expectedSha256, checkSignature = false, devices = devices,
    )

    @Test
    fun completePackageWithMatchingHashIsVerified() {
        val file = otaZip()
        val result = verify(file, file.length(), sha256(file))
        assertTrue(result.detail, result.isVerified)
    }

    @Test
    fun hashComparisonIgnoresCase() {
        val file = otaZip()
        assertTrue(verify(file, file.length(), sha256(file).uppercase()).isVerified)
    }

    @Test
    fun localPackageWithoutPublishedMetadataIsVerifiedStructurally() {
        assertTrue(verify(otaZip()).isVerified)
    }

    @Test
    fun missingPackageFails() {
        assertEquals(Failure.MISSING, verify(null).failure)
        assertEquals(Failure.MISSING, verify(File(tmp.root, "absent.zip")).failure)
    }

    @Test
    fun shortPackageIsIncompleteAndKeptForResuming() {
        val file = otaZip()
        val failure = verify(file, file.length() + 1, sha256(file)).failure
        assertEquals(Failure.INCOMPLETE, failure)
        assertTrue(failure!!.keepsPackage)
    }

    @Test
    fun oversizedPackageIsCorrupt() {
        val file = otaZip()
        val failure = verify(file, file.length() - 1).failure
        assertEquals(Failure.CORRUPT, failure)
        assertFalse(failure!!.keepsPackage)
    }

    @Test
    fun hashMismatchFails() {
        val file = otaZip()
        assertEquals(Failure.HASH_MISMATCH, verify(file, file.length(), "0".repeat(64)).failure)
    }

    @Test
    fun nonZipIsCorrupt() {
        val file = tmp.newFile().apply { writeText("<html>not a package</html>") }
        assertEquals(Failure.CORRUPT, verify(file).failure)
    }

    @Test
    fun zipWithoutOtaMetadataIsCorrupt() {
        assertEquals(Failure.CORRUPT, verify(otaZip(metadata = null)).failure)
    }

    @Test
    fun metadataWithoutTimestampIsCorrupt() {
        assertEquals(Failure.CORRUPT, verify(otaZip(metadata = "ota-type=AB")).failure)
    }

    @Test
    fun abPackageWithoutPayloadIsCorrupt() {
        assertEquals(
            Failure.CORRUPT,
            verify(otaZip(entries = listOf("payload_properties.txt"))).failure,
        )
    }

    @Test
    fun packageForThisDeviceIsVerified() {
        val file = otaZip(metadata = "$abMetadata\npre-device=peridot")
        assertTrue(verify(file, devices = setOf("peridot")).isVerified)
    }

    @Test
    fun packageForAnotherDeviceIsRejected() {
        val file = otaZip(metadata = "$abMetadata\npre-device=marble")
        val failure = verify(file, devices = setOf("peridot")).failure
        assertEquals(Failure.WRONG_DEVICE, failure)
        assertFalse(failure!!.keepsPackage)
    }

    @Test
    fun anyListedDeviceMatches() {
        val file = otaZip(metadata = "$abMetadata\npre-device=marble, peridot")
        assertTrue(verify(file, devices = setOf("peridot", "peridot_global")).isVerified)
    }

    @Test
    fun packageWithoutDeviceIsNotRejectedForIt() {
        assertTrue(verify(otaZip(), devices = setOf("peridot")).isVerified)
    }

    @Test
    fun metadataIsReadWithoutInventingValues() {
        val metadata = OtaMetadataParser(otaZip())
        assertTrue(metadata.isABUpdate)
        assertEquals(1796548064L, metadata.timestamp)
        assertEquals(37, metadata.sdkLevel)
        assertEquals("2026-11-05", metadata.securityPatchLevel)
        assertEquals(emptyList<String>(), metadata.preDevices)
    }

    @Test
    fun expectedSha256OnlyComesFromSha256DownloadIds() {
        val sha = "C51AEC63C18EBC0E9721926C97836560D77E6794ABF1ACA77527A950B8F22209"
        assertEquals(sha.lowercase(), Update(downloadId = sha, osSdkLevel = 0).expectedSha256)
        assertNull(Update(downloadId = Update.LOCAL_ID, osSdkLevel = 0).expectedSha256)
        assertNull(Update(downloadId = "639df74d8f5cc8ab7f5af7c9e1003d51", osSdkLevel = 0).expectedSha256)
    }
}

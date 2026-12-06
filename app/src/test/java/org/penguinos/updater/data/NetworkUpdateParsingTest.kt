/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.penguinos.updater.data.source.network.toUpdate
import org.penguinos.updater.util.UpdateParser

class NetworkUpdateParsingTest {

    @Test
    fun testParsePenguinOtaJsonWithStreamingAndIncremental() {
        val json = """
            [
              {
                "datetime": 1796548064,
                "files": [
                  {
                    "filename": "PenguinOS-celerity-20261206-gms-peridot.zip",
                    "os_patch_level": "2026-11-05",
                    "os_sdk_level": 37,
                    "ota_property_files": "payload_metadata.bin:4908:253390,payload.bin:4908:4065009515,payload_properties.txt:4065014481:156",
                    "sha256": "c51aec63c18ebc0e9721926c97836560d77e6794abf1aca77527a950b8f22209",
                    "size": 4065017835,
                    "url": "https://sourceforge.net/projects/yukiverse/files/Penguin/Peridot/PenguinOS-celerity-20261206-gms-peridot.zip/download"
                  },
                  {
                    "filename": "PenguinOS-celerity-20261206-gms-peridot-delta.zip",
                    "incremental_from": "1796000000",
                    "os_patch_level": "2026-11-05",
                    "os_sdk_level": 37,
                    "ota_property_files": "",
                    "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "size": 123456789,
                    "url": "https://sourceforge.net/projects/yukiverse/files/Penguin/Peridot/PenguinOS-celerity-20261206-gms-peridot-delta.zip/download"
                  }
                ],
                "type": "stable",
                "version": "celerity"
              }
            ]
        """.trimIndent()

        val updates = UpdateParser.parseUpdates(json)
        assertEquals(1, updates.size)

        val full = updates[0].toUpdate(currentIncremental = "1795000000", fallbackSdkLevel = 37)!!
        assertEquals("c51aec63c18ebc0e9721926c97836560d77e6794abf1aca77527a950b8f22209", full.downloadId)
        assertEquals("celerity", full.version)
        assertEquals("2026-11-05", full.osPatchLevel)
        assertEquals(37, full.osSdkLevel)
        assertEquals(4908L, full.payloadOffset)
        assertEquals(4065009515L, full.payloadSize)
        assertEquals(4065014481L, full.payloadPropertiesOffset)
        assertEquals(156L, full.payloadPropertiesSize)
        assertTrue(full.hasPayloadFileRanges())
        assertFalse(full.isIncremental)

        val delta = updates[0].toUpdate(currentIncremental = "1796000000", fallbackSdkLevel = 37)!!
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", delta.downloadId)
        assertTrue(delta.isIncremental)
        assertNull(delta.payloadOffset)
        assertFalse(delta.hasPayloadFileRanges())

        // Blocked incremental falls back to full package
        val fallback = updates[0].toUpdate(
            currentIncremental = "1796000000",
            blockedIds = setOf("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),
            fallbackSdkLevel = 37,
        )!!
        assertEquals(full.downloadId, fallback.downloadId)
        assertFalse(fallback.isIncremental)
    }

    @Test
    fun testParseWrappedResponseAndFallbackFields() {
        val json = """
            {
              "response": [
                {
                  "maintainer": "Yuki",
                  "device": "peridot",
                  "filename": "PenguinOS-celerity-20261206-gms-peridot.zip",
                  "download": "https://sourceforge.net/projects/yukiverse/files/Penguin/Peridot/PenguinOS-celerity-20261206-gms-peridot.zip/download",
                  "timestamp": 1796548064,
                  "sha256": "c51aec63c18ebc0e9721926c97836560d77e6794abf1aca77527a950b8f22209",
                  "size": 4065017835,
                  "buildtype": "user"
                }
              ]
            }
        """.trimIndent()

        val updates = UpdateParser.parseUpdates(json)
        assertEquals(1, updates.size)
        val update = updates[0].toUpdate(currentIncremental = "", fallbackSdkLevel = 37)!!
        assertEquals("celerity", update.version)
        assertEquals(1796548064L, update.timestamp)
        assertEquals(37, update.osSdkLevel)
        assertNotNull(update.downloadUrl)
    }

    @Test
    fun testPrepareTargetUrl() {
        val githubBlob = "https://github.com/Inventor365/evolution-peridot/blob/penguin/peridot.json"
        val normalized = UpdateParser.prepareTargetUrl(githubBlob)
        assertTrue(normalized.startsWith("https://raw.githubusercontent.com/Inventor365/evolution-peridot/penguin/peridot.json"))
        assertTrue(normalized.contains("_nocache="))
    }
}

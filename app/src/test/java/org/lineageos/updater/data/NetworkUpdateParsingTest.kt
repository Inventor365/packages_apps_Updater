/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.updater.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lineageos.updater.data.source.network.toUpdate
import org.lineageos.updater.util.UpdateParser

class NetworkUpdateParsingTest {

    @Test
    fun testParseUserPeridotJson() {
        val json = """
            {
              "response": [
                {
                  "maintainer": "Yuki",
                  "oem": "Xiaomi",
                  "device": "peridot",
                  "filename": "ResurrectedRemix-20261208-UNOFFICIAL-peridot.zip",
                  "download": "https://sourceforge.net/projects/yukiverse/files/rr/peridot/ResurrectedRemix-20261208-UNOFFICIAL-peridot.zip/download",
                  "timestamp": 1796723276,
                  "md5": "5c1bd24108cb14ca83e72478735c085b",
                  "sha256": "e3abc5c916b2201ae145998d62640c02508d4a90f65ffdf7a5bd52ede95cc0e5",
                  "size": 4143852681,
                  "version": "24.0",
                  "buildtype": "UNOFFICIAL",
                  "buildvariant": "gapps",
                  "os_sdk_level": 37,
                  "os_patch_level": "2026-11-01",
                  "forum": "",
                  "gapps": "",
                  "firmware": "https://xmfirmwareupdater.com/archive/firmware/peridot/",
                  "modem": "",
                  "bootloader": "",
                  "recovery": "https://sourceforge.net/projects/ghosuto/files/Peridot/recovery/recovery.img/download",
                  "paypal": "https://paypal.me/okaythisissomethingnew",
                  "telegram": "https://t.me/+aVq_TSmHq0FhY2Y1",
                  "dt": "",
                  "common-dt": "",
                  "kernel": ""
                }
              ]
            }
        """.trimIndent()

        val updates = UpdateParser.parseUpdates(json)

        assertEquals(1, updates.size)
        val raw = updates[0]
        assertEquals("Yuki", raw.maintainer)
        assertEquals("peridot", raw.device)
        assertEquals("ResurrectedRemix-20261208-UNOFFICIAL-peridot.zip", raw.filename)
        assertEquals("24.0", raw.version)
        assertEquals(1796723276L, raw.timestamp)
        assertEquals(4143852681L, raw.size)
        assertEquals("2026-11-01", raw.osPatchLevel)
        assertEquals(37, raw.osSdkLevel)
        assertEquals("https://t.me/+aVq_TSmHq0FhY2Y1", raw.telegram)
        assertEquals("https://paypal.me/okaythisissomethingnew", raw.paypal)

        val update = raw.toUpdate(fallbackSdkLevel = 37)
        assertEquals("e3abc5c916b2201ae145998d62640c02508d4a90f65ffdf7a5bd52ede95cc0e5", update.downloadId)
        assertEquals("24.0", update.version)
        assertEquals(37, update.osSdkLevel)
        assertNotNull(update.downloadUrl)
    }

    @Test
    fun testParseRootArrayJson() {
        val json = """
            [
              {
                "filename": "ResurrectedRemix-24.1-20261220-UNOFFICIAL-peridot.zip",
                "download": "https://sourceforge.net/download",
                "timestamp": 1798000000,
                "version": "24.1"
              }
            ]
        """.trimIndent()

        val updates = UpdateParser.parseUpdates(json)

        assertEquals(1, updates.size)
        val update = updates[0].toUpdate(fallbackSdkLevel = 37)
        assertEquals("24.1", update.version)
        assertEquals(1798000000L, update.timestamp)
        assertEquals(37, update.osSdkLevel)
    }

    @Test
    fun testPrepareTargetUrl() {
        val githubBlob = "https://github.com/Inventor365/evolution-peridot/blob/rr-24.0/peridot.json"
        val normalized = UpdateParser.prepareTargetUrl(githubBlob)
        assertTrue(normalized.startsWith("https://raw.githubusercontent.com/Inventor365/evolution-peridot/rr-24.0/peridot.json"))
        assertTrue(normalized.contains("_nocache="))
    }
}

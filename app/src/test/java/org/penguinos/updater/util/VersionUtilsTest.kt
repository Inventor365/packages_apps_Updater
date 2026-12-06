/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionUtilsTest {

    @Test
    fun testPenguinCodenameAndVariantCleaning() {
        assertTrue(VersionUtils.isSame("celerity", "Celerity Unofficial"))
        assertTrue(VersionUtils.isSame("celerity", "Celerity"))
        assertFalse(VersionUtils.isOlder("celerity", "Celerity Unofficial"))
        assertFalse(VersionUtils.isNewer("celerity", "Celerity Unofficial"))
        assertTrue(VersionUtils.isNewer("celerity-hotfix1", "Celerity Unofficial"))
    }

    @Test
    fun testSemanticAndHotfixVersions() {
        assertTrue(VersionUtils.isNewer("3.12.1", "3.12"))
        assertTrue(VersionUtils.isOlder("3.12", "3.12.1"))
        assertFalse(VersionUtils.isNewer("3.12", "3.12.1"))
        assertTrue(VersionUtils.isNewer("3.12.2", "3.12.1"))
        assertTrue(VersionUtils.isNewer("3.13", "3.12"))
        assertTrue(VersionUtils.isNewer("4.0", "3.12"))
        assertTrue(VersionUtils.isOlder("3.9", "3.12"))
        assertTrue(VersionUtils.isNewer("3.12", "3.9"))
        assertTrue(VersionUtils.isSame("3.12", "3.12"))
        assertTrue(VersionUtils.isSame("3.12", "3.12.0"))
        assertTrue(VersionUtils.isSame("3.12.0", "3.12"))
        assertFalse(VersionUtils.isNewer("3.12", "3.12"))
        assertFalse(VersionUtils.isOlder("3.12", "3.12"))
    }

    @Test
    fun testHotfixSuffixes() {
        assertTrue(VersionUtils.isNewer("3.12-hotfix", "3.12"))
        assertTrue(VersionUtils.isNewer("3.12-hotfix2", "3.12-hotfix1"))
        assertTrue(VersionUtils.isNewer("3.12-p1", "3.12"))
    }

    @Test
    fun testExtractVersionFromFilename() {
        assertEquals(
            "celerity",
            VersionUtils.extractVersionFromFilename("PenguinOS-celerity-20261206-gms-peridot.zip")
        )
        assertEquals(
            "3.12.1",
            VersionUtils.extractVersionFromFilename("PenguinOS-3.12.1-peridot.zip")
        )
        assertEquals(
            "3.12-hotfix1",
            VersionUtils.extractVersionFromFilename("PenguinOS-3.12-hotfix1-peridot.zip")
        )
        assertEquals(
            "3.12-p1",
            VersionUtils.extractVersionFromFilename("PenguinOS-3.12-p1-peridot.zip")
        )
    }
}

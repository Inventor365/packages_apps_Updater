/*
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.util

import org.junit.Assert.assertEquals
import org.junit.Test
import org.penguinos.updater.util.SecurityPatch.Check

class SecurityPatchTest {
    @Test
    fun sameOrNewerSecurityPatchIsFine() {
        assertEquals(Check.OK, SecurityPatch.check("2026-11-05", "2026-11-05", "2026-11-05"))
        assertEquals(Check.OK, SecurityPatch.check("2026-12-01", "2026-11-05", "2026-11-05"))
    }

    @Test
    fun newerReportedLevelIsNotADowngrade() {
        assertEquals(
            Check.MISREPORTED,
            SecurityPatch.check("2026-11-05", "2026-11-05", "2026-12-05"),
        )
    }

    @Test
    fun olderThanTheBuildIsADowngrade() {
        assertEquals(Check.DOWNGRADE, SecurityPatch.check("2026-10-01", "2026-11-05", "2026-11-05"))
        assertEquals(Check.DOWNGRADE, SecurityPatch.check("2026-10-01", "2026-11-05", "2026-12-05"))
    }

    @Test
    fun fallsBackToTheReportedLevel() {
        assertEquals(Check.DOWNGRADE, SecurityPatch.check("2026-10-01", null, "2026-11-05"))
        assertEquals(Check.OK, SecurityPatch.check("2026-11-05", null, "2026-11-05"))
    }

    @Test
    fun unknownLevelsAreNotChecked() {
        assertEquals(Check.OK, SecurityPatch.check(null, "2026-11-05", "2026-11-05"))
        assertEquals(Check.OK, SecurityPatch.check("", "2026-11-05", "2026-11-05"))
        assertEquals(Check.OK, SecurityPatch.check("2026-11", "2026-11-05", "2026-11-05"))
        assertEquals(Check.OK, SecurityPatch.check("2026-11-05", null, null))
    }
}

/*
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.neoteric.ota.util

import android.os.SystemProperties
import java.io.File

/**
 * Tells a real security patch downgrade from one that only looks like it.
 *
 * update_engine refuses updates whose security patch is older than
 * ro.build.version.security_patch. That property can report a newer level than
 * the build has (e.g. for integrity spoofing). The build's own level is in /system/build.prop.
 */
object SecurityPatch {
    const val SPL_DOWNGRADE_HEADER = "SPL_DOWNGRADE=1"

    private const val PROPERTY = "ro.build.version.security_patch"
    private val LEVEL = Regex("""\d{4}-\d{2}-\d{2}""")

    enum class Check {
        OK,
        DOWNGRADE,
        MISREPORTED,
    }

    @JvmStatic
    fun check(packageLevel: String?, installedLevel: String?, reportedLevel: String?): Check {
        val update = packageLevel?.takeIf { LEVEL.matches(it) } ?: return Check.OK
        val reported = reportedLevel?.takeIf { LEVEL.matches(it) }
        val installed = installedLevel?.takeIf { LEVEL.matches(it) } ?: reported
            ?: return Check.OK
        return when {
            update < installed -> Check.DOWNGRADE
            reported != null && update < reported -> Check.MISREPORTED
            else -> Check.OK
        }
    }

    @JvmStatic
    fun check(packageLevel: String?) = check(packageLevel, installedLevel, reportedLevel())

    @JvmStatic
    val installedLevel: String? by lazy {
        runCatching {
            File("/system/build.prop").useLines { lines ->
                lines.firstOrNull { it.startsWith("$PROPERTY=") }?.substringAfter('=')?.trim()
            }
        }.getOrNull()
    }

    @JvmStatic
    fun reportedLevel(): String? = runCatching { SystemProperties.get(PROPERTY) }.getOrNull()
}

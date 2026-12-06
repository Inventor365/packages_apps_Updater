/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.deviceinfo

import android.os.Build
import android.os.SystemProperties
import com.android.settingslib.DeviceInfoUtils as SettingsLibDeviceInfoUtils

object DeviceInfoUtils : SettingsLibDeviceInfoUtils() {

    private const val PROP_AB_DEVICE = "ro.build.ab_update"
    private const val PROP_ALLOW_MAJOR_UPGRADES = "penguin.updater.allow_major_upgrades"
    private const val PROP_BUILD_DATE = "ro.build.date.utc"
    private const val PROP_BUILD_VERSION = "ro.aospa.version"
    private const val PROP_BUILD_VERSION_INCREMENTAL = "ro.build.version.incremental"
    private const val PROP_DEVICE = "ro.aospa.device"
    private const val PROP_DEVICE_PRODUCT = "ro.product.device"
    private const val PROP_DEVICE_VENDOR = "ro.product.vendor.device"
    private const val PROP_NEXT_DEVICE = "ro.updater.next_device"
    private const val PROP_RELEASE_TYPE = "ro.aospa.build.variant"
    private const val PROP_UPDATER_ALLOW_DOWNGRADING = "penguin.updater.allow_downgrading"
    private const val PROP_UPDATE_RECOVERY = "persist.vendor.recovery_update"

    // Read-only
    val androidVersion: String = Build.VERSION.RELEASE

    val buildSecurityPatch: String = Build.VERSION.SECURITY_PATCH

    val sdkLevel: Int = Build.VERSION.SDK_INT

    @JvmStatic
    val buildDateTimestamp: Long = SystemProperties.getLong(PROP_BUILD_DATE, 0)

    @JvmStatic
    val buildVersion: String = SystemProperties.get(PROP_BUILD_VERSION, "")

    @JvmStatic
    val buildVersionIncremental: String = SystemProperties.get(PROP_BUILD_VERSION_INCREMENTAL, "")

    @JvmStatic
    val device: String
        get() = SystemProperties.get(PROP_NEXT_DEVICE)
            .ifEmpty { SystemProperties.get(PROP_DEVICE) }
            .ifEmpty { SystemProperties.get(PROP_DEVICE_PRODUCT) }
            .ifEmpty { Build.DEVICE.orEmpty() }

    /** Every codename this device goes by, as an OTA package would name it in pre-device. */
    @JvmStatic
    val deviceNames: Set<String>
        get() = listOf(
            SystemProperties.get(PROP_NEXT_DEVICE),
            SystemProperties.get(PROP_DEVICE),
            SystemProperties.get(PROP_DEVICE_PRODUCT),
            SystemProperties.get(PROP_DEVICE_VENDOR),
            Build.DEVICE.orEmpty(),
        ).filter { it.isNotEmpty() }.toSet()

    @JvmStatic
    val isABDevice: Boolean = SystemProperties.getBoolean(PROP_AB_DEVICE, false)

    @JvmStatic
    val releaseType: String = SystemProperties.get(PROP_RELEASE_TYPE)

    // Mutable at runtime
    @JvmStatic
    val isDowngradingAllowed: Boolean
        get() = SystemProperties.getBoolean(PROP_UPDATER_ALLOW_DOWNGRADING, false) ||
                SystemProperties.getBoolean("lineage.updater.allow_downgrading", false)

    @JvmStatic
    val isMajorUpdateAllowed: Boolean
        get() = if (SystemProperties.get(PROP_ALLOW_MAJOR_UPGRADES).isNotEmpty()) {
            SystemProperties.getBoolean(PROP_ALLOW_MAJOR_UPGRADES, true)
        } else {
            SystemProperties.getBoolean("lineage.updater.allow_major_upgrades", true)
        }

    @JvmStatic
    var isRecoveryUpdateEnabled: Boolean
        get() = SystemProperties.getBoolean(PROP_UPDATE_RECOVERY, false)
        set(value) = SystemProperties.set(PROP_UPDATE_RECOVERY, value.toString())
}

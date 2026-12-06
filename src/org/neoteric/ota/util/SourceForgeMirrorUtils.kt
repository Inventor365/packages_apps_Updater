/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.neoteric.ota.util

import android.os.SystemProperties
import java.net.URL
import java.util.Locale
import java.util.TimeZone

/**
 * SourceForge mirrors to try next to the one SourceForge picked. A download link resolves to a
 * signed URL on one mirror (`<mirror>.dl.sourceforge.net/project/...?...&st=...`) that any
 * other mirror accepts as well; the download client measures them and uses the fastest.
 */
object SourceForgeMirrorUtils {
    private const val PROP_PREFERRED_MIRROR = "neoteric.updater.sf_mirror"
    private const val PROP_PREFERRED_MIRROR_FALLBACK = "lunaris.updater.sf_mirror"

    private val ASIA_OCEANIA_MIRRORS = listOf(
        "excellmedia", // Hyderabad
        "onboardcloud", // Singapore
        "zenlayer", // Hong Kong
        "twds", // Taipei
    )
    private val EUROPE_AFRICA_MIRRORS = listOf(
        "altushost-swe", // Stockholm
        "netix", // Sofia
        "deac-riga", // Riga
        "yer", // Baku
    )
    private val AMERICAS_MIRRORS = listOf(
        "pilotfiber", // New York
        "gigenet", // Chicago
        "netactuate", // Durham
        "phoenixnap", // Phoenix
        "psychz", // Los Angeles
    )
    private val GLOBAL_FALLBACK_MIRRORS = listOf("onboardcloud", "twds", "altushost-swe", "pilotfiber")

    enum class Region {
        ASIA_OCEANIA, EUROPE_AFRICA, AMERICAS, GLOBAL
    }

    @JvmStatic
    fun detectUserRegion(): Region {
        val country = runCatching { Locale.getDefault().country.uppercase() }.getOrDefault("")
        val timeZone = runCatching { TimeZone.getDefault().id.lowercase() }.getOrDefault("")

        val asiaCountries = setOf(
            "IN", "CN", "TW", "HK", "JP", "KR", "ID", "MY", "SG", "PH", "TH", "VN",
            "PK", "BD", "NP", "LK", "MM", "KH", "LA", "AU", "NZ"
        )
        val europeAfricaCountries = setOf(
            "DE", "FR", "GB", "IT", "ES", "PL", "NL", "RU", "UA", "RO", "SE", "NO",
            "FI", "CZ", "GR", "PT", "BE", "HU", "AT", "CH", "BG", "DK", "IE", "TR",
            "ZA", "EG", "NG", "KE", "MA"
        )
        val americasCountries = setOf(
            "US", "CA", "MX", "BR", "AR", "CL", "CO", "PE", "VE"
        )

        return when {
            timeZone.startsWith("asia/") || timeZone.startsWith("australia/") ||
                    timeZone.startsWith("pacific/") -> Region.ASIA_OCEANIA
            timeZone.startsWith("europe/") || timeZone.startsWith("africa/") ->
                Region.EUROPE_AFRICA
            timeZone.startsWith("america/") -> Region.AMERICAS
            country in asiaCountries -> Region.ASIA_OCEANIA
            country in europeAfricaCountries -> Region.EUROPE_AFRICA
            country in americasCountries -> Region.AMERICAS
            else -> Region.GLOBAL
        }
    }

    @JvmStatic
    fun getPreferredMirror(): String? {
        val prop = runCatching { SystemProperties.get(PROP_PREFERRED_MIRROR) }.getOrNull()
        if (!prop.isNullOrBlank()) return prop.trim()
        val fallback = runCatching { SystemProperties.get(PROP_PREFERRED_MIRROR_FALLBACK) }.getOrNull()
        return if (!fallback.isNullOrBlank()) fallback.trim() else null
    }

    @JvmStatic
    fun getRegionalMirrors(): List<String> {
        val explicit = getPreferredMirror()
        val baseList = when (detectUserRegion()) {
            Region.ASIA_OCEANIA -> ASIA_OCEANIA_MIRRORS
            Region.EUROPE_AFRICA -> EUROPE_AFRICA_MIRRORS
            Region.AMERICAS -> AMERICAS_MIRRORS
            Region.GLOBAL -> GLOBAL_FALLBACK_MIRRORS
        }
        if (explicit.isNullOrBlank()) {
            return baseList
        }
        return listOf(explicit) + baseList.filterNot { it.equals(explicit, ignoreCase = true) }
    }

    @JvmStatic
    fun isSourceForgeDirectMirrorUrl(url: URL): Boolean {
        val host = url.host?.lowercase() ?: return false
        return host.endsWith(".dl.sourceforge.net")
    }

    @JvmStatic
    fun isSourceForgeUrl(urlStr: String): Boolean = urlStr.lowercase().contains("sourceforge.net")

    /**
     * Returns candidate URLs across regional SourceForge mirrors for [originalUrl].
     * Enforces HTTPS for `*.dl.sourceforge.net` mirrors because the app disables cleartext traffic.
     */
    @JvmStatic
    fun getMirrorCandidateUrls(originalUrl: URL): List<URL> {
        if (!isSourceForgeDirectMirrorUrl(originalUrl)) {
            return listOf(originalUrl)
        }

        val scheme = "https"
        val primary = if (originalUrl.protocol.equals(scheme, ignoreCase = true)) {
            originalUrl
        } else {
            URL(scheme, originalUrl.host, originalUrl.file)
        }
        val candidates = mutableListOf(primary)
        for (mirror in getRegionalMirrors()) {
            val host = "$mirror.dl.sourceforge.net"
            val candidate = URL(scheme, host, originalUrl.file)
            if (candidates.none { it.host.equals(host, ignoreCase = true) }) {
                candidates.add(candidate)
            }
        }
        return candidates
    }
}

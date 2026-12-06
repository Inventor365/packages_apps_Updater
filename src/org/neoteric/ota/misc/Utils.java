/*
 * Copyright (C) 2017 The LineageOS Project
 * Copyright (C) 2019 The PixelExperience Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.neoteric.ota.misc;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.os.SystemProperties;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.storage.StorageManager;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONException;
import org.neoteric.ota.R;
import org.neoteric.ota.controller.UpdaterService;
import org.neoteric.ota.download.PartialDownload;
import org.neoteric.ota.model.Update;
import org.neoteric.ota.model.UpdateBaseInfo;
import org.neoteric.ota.model.UpdateInfo;
import org.neoteric.ota.model.UpdateStatus;
import org.neoteric.ota.util.SecurityPatch;
import org.neoteric.ota.util.UpdateParser;
import org.neoteric.ota.util.VersionUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class Utils {

    private static final String TAG = "Utils";

    private Utils() {
    }

    public static File getDownloadPath() {
        return new File(Constants.DOWNLOAD_PATH);
    }

    public static File getExportPath() {
        File dir = new File(Environment.getExternalStorageDirectory(), Constants.EXPORT_PATH);
        if (!dir.isDirectory()) {
            if (dir.exists() || !dir.mkdirs()) {
                throw new RuntimeException("Could not create directory");
            }
        }
        return dir;
    }

    public static File getCachedUpdateList(Context context) {
        return new File(context.getCacheDir(), "updates.json");
    }

    public static boolean isDowngradingAllowed() {
        return SystemProperties.getBoolean(Constants.PROP_ALLOW_DOWNGRADING, false)
                || SystemProperties.getBoolean(Constants.PROP_ALLOW_DOWNGRADING_FALLBACK, false);
    }

    public static boolean isMajorUpgradeAllowed() {
        return SystemProperties.getBoolean(Constants.PROP_ALLOW_MAJOR_UPGRADES, true);
    }

    public static boolean isCompatible(UpdateBaseInfo update) {
        if (SecurityPatch.check(update.getOsPatchLevel()) == SecurityPatch.Check.DOWNGRADE) {
            Log.d(TAG, update.getName() + " blocked by older security patch " + update.getOsPatchLevel());
            return false;
        }
        if (isDowngradingAllowed()) {
            return true;
        }

        String currentVersion = getVersion();
        long currentTimestamp = getBuildDate();

        boolean hasCurrentVer = currentVersion != null && !currentVersion.isEmpty();
        boolean hasUpdateVer = update.getVersion() != null && !update.getVersion().isEmpty();

        boolean isNewerVer = hasCurrentVer && hasUpdateVer
                && VersionUtils.isNewer(update.getVersion(), currentVersion);
        boolean isOlderVer = hasCurrentVer && hasUpdateVer
                && VersionUtils.isOlder(update.getVersion(), currentVersion);
        boolean isSameVer = hasCurrentVer && hasUpdateVer
                && VersionUtils.isSame(update.getVersion(), currentVersion);

        boolean hasCurrentTime = currentTimestamp > 0;
        boolean hasUpdateTime = update.getTimestamp() > 0;

        boolean isNewerTime = hasCurrentTime && hasUpdateTime && update.getTimestamp() > currentTimestamp;
        boolean isOlderTime = hasCurrentTime && hasUpdateTime && update.getTimestamp() <= currentTimestamp;
        boolean isSameTime = hasCurrentTime && hasUpdateTime && update.getTimestamp() == currentTimestamp;

        if (isSameVer && isSameTime) {
            return false;
        }
        if (isNewerVer) {
            return isMajorUpgradeAllowed()
                    || update.getOsSdkLevel() <= 0
                    || update.getOsSdkLevel() <= Build.VERSION.SDK_INT;
        }
        if (isNewerTime && !isOlderVer) {
            return isMajorUpgradeAllowed()
                    || update.getOsSdkLevel() <= 0
                    || update.getOsSdkLevel() <= Build.VERSION.SDK_INT;
        }
        if (isOlderVer && !isNewerTime) {
            Log.d(TAG, update.getName() + " version " + update.getVersion() + " < " + currentVersion);
            return false;
        }
        if (isOlderTime && !isNewerVer) {
            Log.d(TAG, update.getName() + " timestamp " + update.getTimestamp() + " <= " + currentTimestamp);
            return false;
        }
        if (update.getOsSdkLevel() > 0 && update.getOsSdkLevel() < Build.VERSION.SDK_INT
                && !isNewerVer && !isNewerTime) {
            return false;
        }
        return true;
    }

    public static boolean canInstall(UpdateBaseInfo update) {
        if (SecurityPatch.check(update.getOsPatchLevel()) == SecurityPatch.Check.DOWNGRADE) {
            return false;
        }
        if (isDowngradingAllowed()) {
            return true;
        }

        if (Update.LOCAL_ID.equals(update.getDownloadId())) {
            long localBaselineDate = SystemProperties.getLong(Constants.PROP_BUILD_DATE_FALLBACK, getBuildDate());
            if (update.getTimestamp() > 0 && localBaselineDate > 0
                    && update.getTimestamp() < localBaselineDate) {
                return false;
            }
            int sdk = update.getOsSdkLevel();
            if (sdk > 0 && sdk < Build.VERSION.SDK_INT) {
                return false;
            }
            if (sdk > Build.VERSION.SDK_INT && !isMajorUpgradeAllowed()) {
                return false;
            }
            return true;
        }

        String currentVersion = getVersion();
        long currentTimestamp = getBuildDate();

        boolean hasCurrentVer = currentVersion != null && !currentVersion.isEmpty();
        boolean hasUpdateVer = update.getVersion() != null && !update.getVersion().isEmpty();

        boolean isNewerVer = hasCurrentVer && hasUpdateVer
                && VersionUtils.isNewer(update.getVersion(), currentVersion);
        boolean isOlderVer = hasCurrentVer && hasUpdateVer
                && VersionUtils.isOlder(update.getVersion(), currentVersion);

        boolean isNewerTime = currentTimestamp <= 0 || update.getTimestamp() > currentTimestamp;
        boolean isOlderTime = currentTimestamp > 0 && update.getTimestamp() > 0
                && update.getTimestamp() < currentTimestamp;

        if ((isOlderVer && !isNewerTime) || (isOlderTime && !isNewerVer)) {
            return false;
        }
        int sdk = update.getOsSdkLevel();
        if (sdk > 0 && sdk < Build.VERSION.SDK_INT && !isNewerVer && !isNewerTime) {
            return false;
        }
        if (sdk > Build.VERSION.SDK_INT && !isMajorUpgradeAllowed()) {
            return false;
        }
        return isNewerVer || isNewerTime;
    }

    public static UpdateInfo parseJson(File file, boolean compatibleOnly, Context context)
            throws IOException, JSONException {

        StringBuilder json = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            for (String line; (line = br.readLine()) != null; ) {
                json.append(line).append('\n');
            }
        }

        List<Update> parsed = UpdateParser.parseUpdates(json.toString());
        Update best = null;
        for (Update update : parsed) {
            if (compatibleOnly && !isCompatible(update)) {
                Log.d(TAG, "Ignoring incompatible update " + update.getName());
                continue;
            }
            if (best == null || compareUpdates(update, best) > 0) {
                best = update;
            }
        }
        return best;
    }

    private static int compareUpdates(Update a, Update b) {
        int verCmp = VersionUtils.compare(
                a.getVersion() != null ? a.getVersion() : "",
                b.getVersion() != null ? b.getVersion() : "");
        if (verCmp != 0) {
            return verCmp;
        }
        return Long.compare(a.getTimestamp(), b.getTimestamp());
    }

    private static long getBuildDate() {
        long date = SystemProperties.getLong(Constants.PROP_BUILD_DATE, 0);
        if (date <= 0) {
            date = SystemProperties.getLong(Constants.PROP_BUILD_DATE_FALLBACK, 0);
        }
        return date;
    }

    public static String getVersion() {
        String version = SystemProperties.get(Constants.PROP_BUILD_VERSION);
        if (version == null || version.isEmpty()) {
            version = Build.VERSION.RELEASE;
        }
        return version;
    }

    public static String getDevice() {
        String device = SystemProperties.get(Constants.PROP_DEVICE);
        if (device != null && !device.isEmpty()) {
            return device;
        }
        device = SystemProperties.get(Constants.PROP_DEVICE_FALLBACK);
        if (device != null && !device.isEmpty()) {
            return device;
        }
        return Build.DEVICE != null ? Build.DEVICE : "";
    }

    public static Set<String> getDeviceNames() {
        Set<String> names = new LinkedHashSet<>();
        addIfNotEmpty(names, SystemProperties.get(Constants.PROP_DEVICE));
        addIfNotEmpty(names, SystemProperties.get(Constants.PROP_DEVICE_FALLBACK));
        addIfNotEmpty(names, SystemProperties.get(Constants.PROP_DEVICE_VENDOR));
        addIfNotEmpty(names, Build.DEVICE);
        return names;
    }

    private static void addIfNotEmpty(Set<String> set, String value) {
        if (value != null && !value.trim().isEmpty()) {
            set.add(value.trim());
        }
    }

    private static String resolveUrlTemplate(String template, String version, String device,
                                             String date, String lang, String country) {
        if (template == null || template.trim().isEmpty()) {
            return null;
        }
        String url = template.trim()
                .replace("{device}", device)
                .replace("{version}", version)
                .replace("{date}", date != null ? date : "")
                .replace("{lang}", lang != null ? lang : "")
                .replace("{country}", country != null ? country : "");
        if (url.contains("%s")) {
            int count = countFormatPlaceholders(url);
            if (count >= 3 && date != null) {
                url = String.format(Locale.ROOT, url, version, device, date);
            } else if (count == 2) {
                url = String.format(Locale.ROOT, url, version, device);
            } else if (count == 1) {
                url = String.format(Locale.ROOT, url, device);
            }
        }
        return UpdateParser.prepareTargetUrl(url);
    }

    private static int countFormatPlaceholders(String s) {
        int count = 0;
        int idx = 0;
        while ((idx = s.indexOf("%s", idx)) != -1) {
            count++;
            idx += 2;
        }
        return count;
    }

    public static List<String> getJsonUrls(Context context) {
        Set<String> urls = new LinkedHashSet<>();
        String version = getVersion();
        String device = getDevice();

        String propOverride = SystemProperties.get(Constants.PROP_UPDATER_URI);
        if (propOverride == null || propOverride.trim().isEmpty()) {
            propOverride = SystemProperties.get(Constants.PROP_UPDATER_URI_FALLBACK);
        }
        if (propOverride != null && !propOverride.trim().isEmpty()) {
            String resolved = resolveUrlTemplate(propOverride, version, device, null, null, null);
            if (resolved != null) {
                urls.add(resolved);
            }
            return new ArrayList<>(urls);
        }

        if (context != null) {
            String primary = resolveUrlTemplate(
                    context.getString(R.string.updater_server_url),
                    version, device, null, null, null);
            if (primary != null) {
                urls.add(primary);
            }
            String fallback = resolveUrlTemplate(
                    context.getString(R.string.updater_server_url_fallback),
                    version, device, null, null, null);
            if (fallback != null) {
                urls.add(fallback);
            }
        } else {
            urls.add(UpdateParser.prepareTargetUrl(String.format(Locale.ROOT, Constants.OTA_URL, device)));
            urls.add(UpdateParser.prepareTargetUrl(String.format(Locale.ROOT, Constants.OTA_URL_FALLBACK, device)));
        }

        return new ArrayList<>(urls);
    }

    public static String getJsonURL() {
        List<String> urls = getJsonUrls(null);
        return urls.isEmpty() ? "" : urls.get(0);
    }

    public static String getChangelog(Context context, long unixTimestamp) {
        return getChangelog(context, unixTimestamp, null);
    }

    public static String getChangelog(Context context, UpdateInfo update) {
        if (update == null) {
            return "";
        }
        return getChangelog(context, update.getTimestamp(), update.getChangelogUrl());
    }

    private static String getChangelog(Context context, long unixTimestamp, String inlineOrCustomUrl) {
        if (inlineOrCustomUrl != null && !inlineOrCustomUrl.trim().isEmpty()) {
            String trimmed = inlineOrCustomUrl.trim();
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                String fetched = readChangelogFromUrl(UpdateParser.prepareTargetUrl(trimmed));
                if (!fetched.isEmpty()) {
                    return fetched;
                }
            } else {
                return trimmed;
            }
        }

        String version = getVersion();
        String device = getDevice();
        String date = StringGenerator.getChangelogDate(unixTimestamp);
        Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        if (locale == null) {
            locale = Locale.getDefault();
        }
        String lang = locale.getLanguage();
        String country = locale.getCountry();

        Set<String> candidates = new LinkedHashSet<>();
        if (lang != null && !lang.isEmpty() && country != null && !country.isEmpty()) {
            candidates.add(resolveUrlTemplate(
                    context.getString(R.string.changelog_url_locale),
                    version, device, date, lang, country));
        }
        candidates.add(resolveUrlTemplate(
                context.getString(R.string.changelog_url),
                version, device, date, lang, country));
        candidates.add(resolveUrlTemplate(
                context.getString(R.string.changelog_url_device),
                version, device, date, lang, country));
        candidates.add(resolveUrlTemplate(
                context.getString(R.string.menu_changelog_url),
                version, device, date, lang, country));
        candidates.add(UpdateParser.prepareTargetUrl(String.format(
                Locale.ROOT,
                "https://raw.githubusercontent.com/Inventor365/evolution-peridot/refs/heads/neoteric/%s/changelog_%s.txt",
                device, date)));

        for (String url : candidates) {
            if (url == null || url.isEmpty()) continue;
            String changelog = readChangelogFromUrl(url);
            if (changelog != null && !changelog.isEmpty()) {
                return changelog;
            }
        }
        return "";
    }

    public static void triggerUpdate(Context context) {
        final Intent intent = new Intent(context, UpdaterService.class);
        intent.setAction(UpdaterService.ACTION_INSTALL_UPDATE);
        context.startService(intent);
    }

    public static void rebootDevice(Context mContext) {
        PowerManager pm =
                (PowerManager) mContext.getSystemService(Context.POWER_SERVICE);
        pm.reboot(null);
    }

    public static boolean isNetworkAvailable(Context context) {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        Network activeNetwork = cm.getActiveNetwork();
        NetworkCapabilities networkCapabilities = cm.getNetworkCapabilities(activeNetwork);
        if (networkCapabilities != null &&
                networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            return networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    || networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    || networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_USB)
                    || networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        }
        return false;
    }

    public static boolean isNetworkMetered(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(
                Context.CONNECTIVITY_SERVICE);
        return cm.isActiveNetworkMetered();
    }

    public static boolean checkForNewUpdates(File oldJson, File newJson, boolean fromBoot, Context context)
            throws IOException, JSONException {
        if (!oldJson.exists() || fromBoot) {
            return parseJson(newJson, true, context) != null;
        }
        UpdateInfo oldUpdate = parseJson(oldJson, true, context);
        UpdateInfo newUpdate = parseJson(newJson, true, context);
        if (oldUpdate == null || newUpdate == null) {
            return false;
        }
        return !oldUpdate.getDownloadId().equals(newUpdate.getDownloadId());
    }

    public static long getZipEntryOffset(ZipFile zipFile, String entryPath) {
        final int FIXED_HEADER_SIZE = 30;
        Enumeration<? extends ZipEntry> zipEntries = zipFile.entries();
        long offset = 0;
        while (zipEntries.hasMoreElements()) {
            ZipEntry entry = zipEntries.nextElement();
            int n = entry.getName().length();
            int m = entry.getExtra() == null ? 0 : entry.getExtra().length;
            int headerSize = FIXED_HEADER_SIZE + n + m;
            offset += headerSize;
            if (entry.getName().equals(entryPath)) {
                return offset;
            }
            offset += entry.getCompressedSize();
        }
        Log.e(TAG, "Entry " + entryPath + " not found");
        throw new IllegalArgumentException("The given entry was not found");
    }

    private static void removeUncryptFiles(File downloadPath) {
        File[] uncryptFiles = downloadPath.listFiles(
                (dir, name) -> name.endsWith(Constants.UNCRYPT_FILE_EXT));
        if (uncryptFiles == null) {
            return;
        }
        for (File file : uncryptFiles) {
            Log.d(TAG, "Deleting " + file.getAbsolutePath());
            if (!file.delete()) {
                Log.e(TAG, "Failed to delete " + file.getAbsolutePath());
            }
        }
    }

    public static void cleanupDownloadsDir(Context context) {
        cleanupDownloadsDirExcept(null);
    }

    public static void cleanupDownloadsDirExcept(File keepDestination) {
        File downloadPath = getDownloadPath();
        removeUncryptFiles(downloadPath);
        if (!downloadPath.isDirectory()) {
            return;
        }
        File[] files = downloadPath.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (keepDestination != null && PartialDownload.belongsTo(file, keepDestination)) {
                continue;
            }
            Log.d(TAG, "Deleting " + file.getAbsolutePath());
            if (!file.delete()) {
                Log.e(TAG, "Failed to delete " + file.getAbsolutePath());
            }
        }
    }

    public static boolean isABDevice() {
        return SystemProperties.getBoolean(Constants.PROP_AB_DEVICE, false);
    }

    public static boolean isEncrypted(Context context, File file) {
        StorageManager sm = (StorageManager) context.getSystemService(Context.STORAGE_SERVICE);
        if (sm == null) {
            return false;
        }
        return sm.isEncrypted(file);
    }

    public static long getUpdateCheckInterval() {
        return AlarmManager.INTERVAL_DAY;
    }

    public static String calculateMD5(File updateFile) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            Log.e(TAG, "Exception while getting digest", e);
            return null;
        }

        try (InputStream is = new FileInputStream(updateFile)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = is.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            byte[] md5sum = digest.digest();
            BigInteger bigInt = new BigInteger(1, md5sum);
            return String.format("%32s", bigInt.toString(16)).replace(' ', '0');
        } catch (FileNotFoundException e) {
            Log.e(TAG, "Exception while getting FileInputStream", e);
            return null;
        } catch (IOException e) {
            throw new RuntimeException("Unable to process file for MD5", e);
        }
    }

    @SuppressLint("DefaultLocale")
    public static String readableFileSize(long size) {
        if (size < 0) size = 0;
        String[] units = new String[]{"B", "kB", "MB", "GB", "TB", "PB"};
        int mod = 1024;
        double power = (size > 0) ? Math.floor(Math.log(size) / Math.log(mod)) : 0;
        String unit = units[(int) Math.min(power, units.length - 1)];
        double result = size / Math.pow(mod, power);
        if (unit.equals("B") || unit.equals("kB") || unit.equals("MB")) {
            return String.format("%d %s", (int) result, unit);
        }
        return String.format("%01.2f %s", result, unit);
    }

    public static int getPersistentStatus(Context context) {
        SharedPreferences preferences = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context);
        return preferences.getInt(Constants.PREF_CURRENT_PERSISTENT_STATUS, UpdateStatus.Persistent.UNKNOWN);
    }

    @SuppressLint("ApplySharedPref")
    public static void setPersistentStatus(Context context, int status) {
        SharedPreferences preferences = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context);
        preferences.edit().putInt(Constants.PREF_CURRENT_PERSISTENT_STATUS, status).commit();
    }

    public static void doHapticFeedback(Context context, Vibrator vibrator) {
        if (vibrator != null &&
                Settings.System.getInt(
                        context.getContentResolver(),
                        Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0) {
            vibrator.vibrate(VibrationEffect.get(VibrationEffect.EFFECT_CLICK));
        }
    }

    public static String readChangelogFromUrl(String url) {
        HttpURLConnection conn = null;
        try {
            URL current = new URL(url);
            for (int redirects = 0; redirects < 5; redirects++) {
                conn = (HttpURLConnection) current.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setUseCaches(false);
                conn.setRequestProperty("User-Agent", "org.neoteric.ota");
                conn.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0");
                conn.setRequestProperty("Pragma", "no-cache");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.connect();
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || location.isEmpty()) {
                        return "";
                    }
                    current = new URL(current, location);
                    continue;
                }
                if (code < 200 || code >= 300) {
                    return "";
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(line);
                    }
                }
                return sb.toString().trim();
            }
            return "";
        } catch (Exception e) {
            Log.d(TAG, "Could not fetch changelog from " + url + ": " + e.getMessage());
            return "";
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}

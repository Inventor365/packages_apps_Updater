/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package net.pixelos.ota.controller;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.ServiceSpecificException;
import android.os.UpdateEngine;
import android.os.UpdateEngineCallback;
import android.text.TextUtils;
import android.util.Log;

import androidx.preference.PreferenceManager;

import net.pixelos.ota.UpdaterApplication;
import net.pixelos.ota.data.Update;
import net.pixelos.ota.data.UpdateStatus;
import net.pixelos.ota.data.UserPreferencesRepository;
import net.pixelos.ota.download.SingleRangeHttpFetcher;
import net.pixelos.ota.misc.Constants;
import net.pixelos.ota.misc.Utils;
import net.pixelos.ota.util.SecurityPatch;
import net.pixelos.ota.util.ZipEntryLocator;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

class ABUpdateInstaller {

    private static final String TAG = "ABUpdateInstaller";

    private static final String PREF_INSTALLING_AB_ID = "installing_ab_id";
    private static final String PREF_INSTALLING_SUSPENDED_AB_ID = "installing_suspended_ab_id";

    private static ABUpdateInstaller sInstance = null;

    private final UpdaterController mUpdaterController;
    private final UserPreferencesRepository mUserPreferencesRepository;
    private final Context mContext;
    private String mDownloadId;

    private final UpdateEngine mUpdateEngine;
    private boolean mBound;
    private volatile boolean mStartingInstall;

    private boolean mFinalizing;
    private int mProgress;

    private final UpdateEngineCallback mUpdateEngineCallback = new UpdateEngineCallback() {

        @Override
        public void onStatusUpdate(int status, float percent) {
            Update update = mUpdaterController.getUpdate(mDownloadId);
            if (update == null) {
                // We read the id from a preference, the update could no longer exist
                installationDone(status == UpdateEngine.UpdateStatusConstants.UPDATED_NEED_REBOOT);
                return;
            }

            switch (status) {
                case UpdateEngine.UpdateStatusConstants.DOWNLOADING:
                case UpdateEngine.UpdateStatusConstants.VERIFYING:
                case UpdateEngine.UpdateStatusConstants.FINALIZING: {
                    mStartingInstall = false;
                    if (update.getStatus() != UpdateStatus.INSTALLING) {
                        update = update.withStatus(UpdateStatus.INSTALLING);
                        mUpdaterController.setUpdate(mDownloadId, update);
                        mUpdaterController.notifyUpdateChange(mDownloadId);
                    }
                    mProgress = Math.round(percent * 100);
                    mFinalizing = status == UpdateEngine.UpdateStatusConstants.FINALIZING;
                    update = update.toBuilder()
                            .setInstallProgress(mProgress)
                            .setFinalizing(mFinalizing)
                            .build();
                    mUpdaterController.setUpdate(mDownloadId, update);
                    mUpdaterController.notifyInstallProgress(mDownloadId);
                }
                break;

                case UpdateEngine.UpdateStatusConstants.UPDATED_NEED_REBOOT: {
                    installationDone(true);
                    update = update.toBuilder()
                            .setInstallProgress(0)
                            .setStatus(UpdateStatus.UPDATED_NEED_REBOOT)
                            .build();
                    mUpdaterController.setUpdate(mDownloadId, update);
                    mUpdaterController.notifyUpdateChange(mDownloadId);
                }
                break;

                case UpdateEngine.UpdateStatusConstants.IDLE: {
                    if (mStartingInstall) {
                        // update_engine emits IDLE right on bind() before applyPayload() runs.
                        break;
                    }
                    // The service was restarted because we thought we were installing an
                    // update, but we aren't, so clear everything.
                    installationDone(false);
                }
                break;
            }
        }

        @Override
        public void onPayloadApplicationComplete(int errorCode) {
            if (errorCode != UpdateEngine.ErrorCodeConstants.SUCCESS) {
                installationDone(false);
                mUpdaterController.markInstallationFailed(mDownloadId);
                mUpdaterController.notifyUpdateChange(mDownloadId);
            }
        }
    };

    static synchronized boolean isInstallingUpdate(Context context) {
        SharedPreferences pref = PreferenceManager.getDefaultSharedPreferences(context);
        return pref.getString(ABUpdateInstaller.PREF_INSTALLING_AB_ID, null) != null ||
                pref.getString(Constants.PREF_NEEDS_REBOOT_ID, null) != null;
    }

    static synchronized boolean isInstallingUpdate(Context context, String downloadId) {
        SharedPreferences pref = PreferenceManager.getDefaultSharedPreferences(context);
        return downloadId.equals(pref.getString(ABUpdateInstaller.PREF_INSTALLING_AB_ID, null)) ||
                TextUtils.equals(pref.getString(Constants.PREF_NEEDS_REBOOT_ID, null), downloadId);
    }

    static synchronized boolean isInstallingUpdateSuspended(Context context) {
        SharedPreferences pref = PreferenceManager.getDefaultSharedPreferences(context);
        return pref.getString(ABUpdateInstaller.PREF_INSTALLING_SUSPENDED_AB_ID, null) != null;
    }

    static synchronized boolean isWaitingForReboot(Context context, String downloadId) {
        String waitingId = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(Constants.PREF_NEEDS_REBOOT_ID, null);
        return TextUtils.equals(waitingId, downloadId);
    }

    private boolean shouldEnablePerformanceMode(boolean userPreferenceEnabled) {
        return ((UpdaterApplication) mContext).getBatteryMonitor()
                .getCurrentBatteryState().isAcCharging()
                || userPreferenceEnabled;
    }

    private void applyPerformanceMode(boolean userPreferenceEnabled) {
        try {
            mUpdateEngine.setPerformanceMode(shouldEnablePerformanceMode(userPreferenceEnabled));
        } catch (Throwable e) {
            Log.w(TAG, "Could not set performance mode", e);
        }
    }

    private ABUpdateInstaller(Context context, UpdaterController updaterController,
            UserPreferencesRepository userPreferencesRepository) {
        mUpdaterController = updaterController;
        mUserPreferencesRepository = userPreferencesRepository;
        mContext = context.getApplicationContext();
        mUpdateEngine = new UpdateEngine();
    }

    static synchronized ABUpdateInstaller getInstance(Context context,
            UpdaterController updaterController,
            UserPreferencesRepository userPreferencesRepository) {
        if (sInstance == null) {
            sInstance = new ABUpdateInstaller(context, updaterController,
                    userPreferencesRepository);
        }
        return sInstance;
    }

    public void install(String downloadId) {
        if (isInstallingUpdate(mContext)) {
            Log.e(TAG, "Already installing an update");
            return;
        }

        mDownloadId = downloadId;

        File file = mUpdaterController.getUpdate(mDownloadId).getFile();
        install(file, downloadId);
    }

    public void install(File file, String downloadId) {
        if (!file.exists()) {
            Log.e(TAG, "The given update doesn't exist");
            mUpdaterController.markInstallationFailed(downloadId);
            mUpdaterController.notifyUpdateChange(downloadId);
            return;
        }

        Update update = mUpdaterController.getUpdate(downloadId);
        SecurityPatch.Check splCheck = update != null
                ? SecurityPatch.check(update.getOsPatchLevel()) : SecurityPatch.Check.OK;
        if (splCheck == SecurityPatch.Check.DOWNGRADE) {
            Log.e(TAG, "Refusing real security patch downgrade: " + update.getOsPatchLevel());
            mUpdaterController.markInstallationFailed(downloadId);
            mUpdaterController.notifyUpdateChange(downloadId);
            return;
        }

        long offset;
        long payloadSize;
        String[] headerKeyValuePairs;
        try {
            ZipEntryLocator.StoredEntry payload =
                    ZipEntryLocator.locateStored(file, Constants.AB_PAYLOAD_BIN_PATH);
            offset = payload.getDataOffset();
            payloadSize = payload.getSize();
            try (ZipFile zipFile = new ZipFile(file)) {
                ZipEntry payloadPropEntry = zipFile.getEntry(Constants.AB_PAYLOAD_PROPERTIES_PATH);
                if (payloadPropEntry == null) {
                    throw new IOException("Missing " + Constants.AB_PAYLOAD_PROPERTIES_PATH);
                }
                try (InputStream is = zipFile.getInputStream(payloadPropEntry);
                     InputStreamReader isr = new InputStreamReader(is);
                     BufferedReader br = new BufferedReader(isr)) {
                    List<String> lines = new ArrayList<>();
                    for (String line; (line = br.readLine()) != null;) {
                        String trimmed = line.trim();
                        if (!trimmed.isEmpty()) {
                            lines.add(trimmed);
                        }
                    }
                    if (splCheck == SecurityPatch.Check.MISREPORTED
                            && !lines.contains(SecurityPatch.SPL_DOWNGRADE_HEADER)) {
                        Log.i(TAG, "Adding SPL_DOWNGRADE=1 for spoofed security patch property");
                        lines.add(SecurityPatch.SPL_DOWNGRADE_HEADER);
                    }
                    headerKeyValuePairs = lines.toArray(new String[0]);
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            Log.e(TAG, "Could not prepare " + file, e);
            mUpdaterController.markInstallationFailed(downloadId);
            mUpdaterController.notifyUpdateChange(downloadId);
            return;
        }

        String zipFileUri = "file://" + file.getAbsolutePath();
        applyUpdate(zipFileUri, offset, payloadSize, headerKeyValuePairs);
    }

    public void installStreaming(String downloadId) {
        if (isInstallingUpdate(mContext)) {
            Log.e(TAG, "Already installing an update");
            return;
        }

        mDownloadId = downloadId;

        Update update = mUpdaterController.getUpdate(mDownloadId);
        String downloadUrl = update.getDownloadUrl();

        new Thread(() -> {
            try {
                SecurityPatch.Check splCheck = SecurityPatch.check(update.getOsPatchLevel());
                if (splCheck == SecurityPatch.Check.DOWNGRADE) {
                    throw new IOException("Refusing real security patch downgrade");
                }
                String[] rawHeaders = fetchPayloadProperties(downloadUrl,
                        update.getPayloadPropertiesOffset(),
                        update.getPayloadPropertiesSize());
                List<String> lines = new ArrayList<>();
                for (String line : rawHeaders) {
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty()) {
                        lines.add(trimmed);
                    }
                }
                if (splCheck == SecurityPatch.Check.MISREPORTED
                        && !lines.contains(SecurityPatch.SPL_DOWNGRADE_HEADER)) {
                    lines.add(SecurityPatch.SPL_DOWNGRADE_HEADER);
                }
                applyUpdate(downloadUrl, update.getPayloadOffset(),
                        update.getPayloadSize(), lines.toArray(new String[0]));
            } catch (IOException | ServiceSpecificException e) {
                Log.e(TAG, "Could not prepare streaming update", e);
                mUpdaterController.markInstallationFailed(downloadId);
                mUpdaterController.notifyUpdateChange(downloadId);
            }
        }, "UpdaterStreamingInstall").start();
    }

    private String[] fetchPayloadProperties(String downloadUrl, long offset, long size)
            throws IOException {
        SingleRangeHttpFetcher fetcher = new SingleRangeHttpFetcher(downloadUrl);
        byte[] data = fetcher.download(offset, size);
        return new String(data, StandardCharsets.UTF_8).split("\n");
    }

    private void applyUpdate(String url, long offset, long size,
            String[] headerKeyValuePairs) {
        mStartingInstall = true;
        if (!mBound) {
            mBound = mUpdateEngine.bind(mUpdateEngineCallback);
            if (!mBound) {
                mStartingInstall = false;
                Log.e(TAG, "Could not bind");
                mUpdaterController.markInstallationFailed(mDownloadId);
                mUpdaterController.notifyUpdateChange(mDownloadId);
                return;
            }
        }

        applyPerformanceMode(mUserPreferencesRepository.getAbPerfModeBlocking());

        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .putString(PREF_INSTALLING_AB_ID, mDownloadId)
                .apply();

        try {
            mUpdateEngine.applyPayload(url, offset, size, headerKeyValuePairs);
        } catch (ServiceSpecificException e) {
            mStartingInstall = false;
            if (e.errorCode == 66 /* kUpdateAlreadyInstalled */) {
                installationDone(true);
                Update update = mUpdaterController.getUpdate(mDownloadId);
                mUpdaterController.setUpdate(mDownloadId,
                        update.withStatus(UpdateStatus.UPDATED_NEED_REBOOT));
                mUpdaterController.notifyUpdateChange(mDownloadId);
                return;
            }
            Log.e(TAG, "applyPayload failed: errorCode=" + e.errorCode, e);
            installationDone(false);
            mUpdaterController.markInstallationFailed(mDownloadId);
            mUpdaterController.notifyUpdateChange(mDownloadId);
            return;
        }

        Update update = mUpdaterController.getUpdate(mDownloadId);
        mUpdaterController.setUpdate(mDownloadId,
                update.withStatus(UpdateStatus.INSTALLING));
        mUpdaterController.notifyUpdateChange(mDownloadId);

    }

    public void reconnect() {
        if (!isInstallingUpdate(mContext)) {
            Log.e(TAG, "reconnect: Not installing any update");
            return;
        }

        if (mBound) {
            return;
        }

        mDownloadId = PreferenceManager.getDefaultSharedPreferences(mContext)
                .getString(PREF_INSTALLING_AB_ID, null);

        // We will get a status notification as soon as we are connected
        mBound = mUpdateEngine.bind(mUpdateEngineCallback);
        if (!mBound) {
            Log.e(TAG, "Could not bind");
            return;
        }

        applyPerformanceMode(mUserPreferencesRepository.getAbPerfModeBlocking());
    }

    private void installationDone(boolean needsReboot) {
        String id = needsReboot ? mDownloadId : null;
        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .putString(Constants.PREF_NEEDS_REBOOT_ID, id)
                .remove(PREF_INSTALLING_AB_ID)
                .apply();
    }

    public void cancel() {
        if (!isInstallingUpdate(mContext)) {
            Log.e(TAG, "cancel: Not installing any update");
            return;
        }

        if (!mBound) {
            Log.e(TAG, "Not connected to update engine");
            return;
        }

        try {
            mUpdateEngine.cancel();
        } catch (Exception e) {
            Log.w(TAG, "Could not cancel update_engine", e);
        }
        mStartingInstall = false;
        installationDone(false);

        Update update = mUpdaterController.getUpdate(mDownloadId);
        mUpdaterController.setUpdate(mDownloadId,
                update.withStatus(UpdateStatus.INSTALLATION_CANCELLED));
        mUpdaterController.notifyUpdateChange(mDownloadId);

    }

    public void suspend() {
        if (!isInstallingUpdate(mContext)) {
            Log.e(TAG, "cancel: Not installing any update");
            return;
        }

        if (!mBound) {
            Log.e(TAG, "Not connected to update engine");
            return;
        }

        try {
            mUpdateEngine.suspend();
        } catch (Exception e) {
            Log.w(TAG, "Could not suspend update_engine", e);
            return;
        }

        Update update = mUpdaterController.getUpdate(mDownloadId);
        mUpdaterController.setUpdate(mDownloadId,
                update.withStatus(UpdateStatus.INSTALLATION_SUSPENDED));
        mUpdaterController.notifyUpdateChange(mDownloadId);

        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .putString(PREF_INSTALLING_SUSPENDED_AB_ID, mDownloadId)
                .apply();

    }

    public void resume() {
        if (!isInstallingUpdateSuspended(mContext)) {
            Log.e(TAG, "cancel: No update is suspended");
            return;
        }

        if (!mBound) {
            Log.e(TAG, "Not connected to update engine");
            return;
        }

        try {
            mUpdateEngine.resume();
        } catch (Exception e) {
            Log.w(TAG, "Could not resume update_engine", e);
            return;
        }


        Update update = mUpdaterController.getUpdate(mDownloadId);
        mUpdaterController.setUpdate(mDownloadId, update.toBuilder()
                .setStatus(UpdateStatus.INSTALLING)
                .setInstallProgress(mProgress)
                .setFinalizing(mFinalizing)
                .build());
        mUpdaterController.notifyUpdateChange(mDownloadId);
        mUpdaterController.notifyInstallProgress(mDownloadId);

        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .remove(PREF_INSTALLING_SUSPENDED_AB_ID)
                .apply();

    }
}

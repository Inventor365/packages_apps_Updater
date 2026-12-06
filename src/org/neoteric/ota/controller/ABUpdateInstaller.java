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
package org.neoteric.ota.controller;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.UpdateEngine;
import android.os.UpdateEngineCallback;
import android.util.Log;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.preference.PreferenceManager;

import org.neoteric.ota.misc.Constants;
import org.neoteric.ota.misc.Utils;
import org.neoteric.ota.model.Update;
import org.neoteric.ota.model.UpdateStatus;
import org.neoteric.ota.util.InstallFailure;
import org.neoteric.ota.util.OtaMetadataParser;
import org.neoteric.ota.util.SecurityPatch;
import org.neoteric.ota.util.ZipEntryLocator;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class ABUpdateInstaller {

    private static final String TAG = "ABUpdateInstaller";
    public static final String ACTION_RESTART_PENDING = "action_restart_pending";

    private static final int STATUS_CLEANUP_PREVIOUS_UPDATE = 11;
    private static final byte[] PAYLOAD_MAGIC = {'C', 'r', 'A', 'U'};

    @SuppressLint("StaticFieldLeak")
    private static ABUpdateInstaller sInstance = null;

    public static boolean sNeedsReboot = false;

    private final UpdaterController mUpdaterController;
    private final Context mContext;
    private volatile String mDownloadId;

    private final LocalBroadcastManager mBroadcastManager;
    private volatile boolean mStarting;

    private final UpdateEngineCallback mUpdateEngineCallback = new UpdateEngineCallback() {

        @Override
        public void onStatusUpdate(int status, float percent) {
            if (mStarting) {
                if (status == UpdateEngine.UpdateStatusConstants.IDLE) {
                    return;
                }
                mStarting = false;
            }

            boolean isOperationOnProgress = status != UpdateEngine.UpdateStatusConstants.UPDATED_NEED_REBOOT &&
                    status != UpdateEngine.UpdateStatusConstants.IDLE;
            Update update = mUpdaterController.getCurrentUpdate();
            if (isOperationOnProgress && update == null) {
                Log.d(TAG, "There's an installation running, waiting before getting info");
                for (int i = 0; i <= 10; i++) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ignored) {
                    }
                    update = mUpdaterController.getCurrentUpdate();
                    if (update != null) {
                        Log.d(TAG, "Update found!");
                        break;
                    }
                }
            }

            if (update == null && status == UpdateEngine.UpdateStatusConstants.UPDATED_NEED_REBOOT) {
                Log.d(TAG, "Pending reboot found");
                installationDone(true);
                return;
            }

            if (update == null) {
                installationDone(false);
                return;
            }

            switch (status) {
                case UpdateEngine.UpdateStatusConstants.UPDATE_AVAILABLE:
                case UpdateEngine.UpdateStatusConstants.DOWNLOADING:
                case UpdateEngine.UpdateStatusConstants.VERIFYING:
                case UpdateEngine.UpdateStatusConstants.FINALIZING:
                case STATUS_CLEANUP_PREVIOUS_UPDATE: {
                    if (update.getStatus() != UpdateStatus.INSTALLING) {
                        mUpdaterController.setStatus(UpdateStatus.INSTALLING);
                        mUpdaterController.notifyUpdateChange(UpdateStatus.INSTALLING);
                    }
                    if (status == UpdateEngine.UpdateStatusConstants.DOWNLOADING ||
                            status == UpdateEngine.UpdateStatusConstants.FINALIZING) {
                        int progress = Math.round(percent * 100);
                        mUpdaterController.getInstallInfo().setProgress(progress);
                    }
                    boolean finalizing = status == UpdateEngine.UpdateStatusConstants.FINALIZING;
                    mUpdaterController.getInstallInfo().setFinalizing(finalizing);
                    mUpdaterController.notifyInstallProgress();
                }
                break;

                case UpdateEngine.UpdateStatusConstants.UPDATED_NEED_REBOOT: {
                    installationDone(true);
                    mUpdaterController.getInstallInfo().setProgress(0);
                    mUpdaterController.removeUpdate(false);
                }
                break;

                case UpdateEngine.UpdateStatusConstants.IDLE: {
                    installationDone(false);
                    if (update.getStatus() == UpdateStatus.INSTALLING) {
                        update.setInstallFailure(InstallFailure.GENERIC);
                        mUpdaterController.setStatus(UpdateStatus.INSTALLATION_FAILED);
                        mUpdaterController.notifyUpdateChange(UpdateStatus.INSTALLATION_FAILED);
                    }
                }
                break;
            }
        }

        @Override
        public void onPayloadApplicationComplete(int errorCode) {
            mStarting = false;
            if (errorCode == UpdateEngine.ErrorCodeConstants.SUCCESS) {
                return;
            }
            Update update = mUpdaterController.getCurrentUpdate();
            if (InstallFailure.isUserCanceled(errorCode)) {
                Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.VERIFIED);
                installationDone(false);
                mUpdaterController.getInstallInfo().setProgress(0);
                if (update != null) {
                    update.setInstallFailure(null);
                }
                mUpdaterController.setStatus(UpdateStatus.VERIFIED);
                mUpdaterController.notifyUpdateChange(UpdateStatus.VERIFIED);
                return;
            }
            Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.UNKNOWN);
            installationDone(false);
            mUpdaterController.getInstallInfo().setProgress(0);
            if (update != null) {
                update.setInstallFailure(InstallFailure.fromErrorCode(errorCode));
            }
            mUpdaterController.setStatus(UpdateStatus.INSTALLATION_FAILED);
            mUpdaterController.notifyUpdateChange(UpdateStatus.INSTALLATION_FAILED);
        }
    };

    private UpdateEngine mUpdateEngine;
    private boolean mBound;

    private ABUpdateInstaller(Context context, UpdaterController updaterController) {
        mBroadcastManager = LocalBroadcastManager.getInstance(context);
        mUpdaterController = updaterController;
        mContext = context.getApplicationContext();
        mUpdateEngine = new UpdateEngine();
    }

    static synchronized boolean isInstallingUpdate(Context context) {
        if (needsReboot()) {
            return true;
        }
        SharedPreferences pref = PreferenceManager.getDefaultSharedPreferences(context);
        return pref.getString(Constants.PREF_INSTALLING_AB_ID, null) != null;
    }

    public static synchronized boolean needsReboot() {
        return sNeedsReboot;
    }

    static synchronized ABUpdateInstaller getInstance(Context context,
                                                      UpdaterController updaterController) {
        if (sInstance == null) {
            sInstance = new ABUpdateInstaller(context, updaterController);
        }
        return sInstance;
    }

    private void failInstall(InstallFailure failure) {
        Update update = mUpdaterController.getCurrentUpdate();
        if (update != null) {
            update.setInstallFailure(failure);
        }
        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .remove(Constants.PREF_INSTALLING_AB_ID)
                .apply();
        mUpdaterController.setStatus(UpdateStatus.INSTALLATION_FAILED);
        mUpdaterController.notifyUpdateChange(UpdateStatus.INSTALLATION_FAILED);
    }

    void install() {
        if (isInstallingUpdate(mContext)) {
            Log.e(TAG, "Already installing an update");
            return;
        }

        Update current = mUpdaterController.getCurrentUpdate();
        if (current == null) {
            Log.e(TAG, "No current update to install");
            return;
        }
        mDownloadId = current.getDownloadId();

        File file = current.getFile();
        if (file == null || !file.exists()) {
            Log.e(TAG, "The given update doesn't exist");
            failInstall(InstallFailure.PREPARE);
            return;
        }

        long offset;
        String[] headerKeyValuePairs;
        String securityPatch;
        try {
            ZipEntryLocator.StoredEntry payload =
                    ZipEntryLocator.locateStored(file, Constants.AB_PAYLOAD_BIN_PATH);
            offset = payload.getDataOffset();
            checkPayloadMagic(file, offset);

            try (ZipFile zipFile = new ZipFile(file)) {
                ZipEntry payloadPropEntry = zipFile.getEntry(Constants.AB_PAYLOAD_PROPERTIES_PATH);
                if (payloadPropEntry == null) {
                    throw new IOException("Missing " + Constants.AB_PAYLOAD_PROPERTIES_PATH);
                }
                try (InputStream is = zipFile.getInputStream(payloadPropEntry);
                     InputStreamReader isr = new InputStreamReader(is, StandardCharsets.UTF_8);
                     BufferedReader br = new BufferedReader(isr)) {
                    List<String> lines = new ArrayList<>();
                    for (String line; (line = br.readLine()) != null; ) {
                        String trimmed = line.trim();
                        if (!trimmed.isEmpty()) {
                            lines.add(trimmed);
                        }
                    }
                    headerKeyValuePairs = lines.toArray(new String[0]);
                }
            }
            securityPatch = new OtaMetadataParser(file).getSecurityPatchLevel();
        } catch (IOException | IllegalArgumentException e) {
            Log.e(TAG, "Could not prepare " + file, e);
            failInstall(InstallFailure.PREPARE);
            return;
        }

        headerKeyValuePairs = checkSecurityPatch(securityPatch, headerKeyValuePairs);
        if (headerKeyValuePairs == null) {
            return;
        }

        if (!mBound) {
            try {
                mBound = mUpdateEngine.bind(mUpdateEngineCallback);
            } catch (NullPointerException e) {
                Log.e(TAG, "Failed to bind", e);
                mBound = false;
            }
            if (!mBound) {
                Log.e(TAG, "Could not bind");
                failInstall(InstallFailure.GENERIC);
                return;
            }
        }

        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .putString(Constants.PREF_INSTALLING_AB_ID, mDownloadId)
                .apply();
        current.setInstallFailure(null);
        mUpdaterController.setStatus(UpdateStatus.INSTALLING);
        mUpdaterController.notifyUpdateChange(UpdateStatus.INSTALLING);

        String[] finalHeaderKeyValuePairs = headerKeyValuePairs;
        mStarting = true;
        new Thread(() -> {
            try {
                String zipFileUri = "file://" + file.getAbsolutePath();
                mUpdateEngine.applyPayload(zipFileUri, offset, 0, finalHeaderKeyValuePairs);
            } catch (Exception e) {
                mStarting = false;
                Log.e(TAG, "Failed to apply payload", e);
                installationDone(false);
                failInstall(InstallFailure.PREPARE);
            }
        }, "UpdaterApplyPayload").start();
    }

    private String[] checkSecurityPatch(String packageLevel, String[] headerKeyValuePairs) {
        String installed = SecurityPatch.getInstalledLevel();
        String reported = SecurityPatch.reportedLevel();
        SecurityPatch.Check check = SecurityPatch.check(packageLevel, installed, reported);
        Log.i(TAG, "Security patch of " + mDownloadId + ": " + packageLevel + ", installed build "
                + installed + ", reported " + reported + ": " + check);
        switch (check) {
            case DOWNGRADE:
                failInstall(InstallFailure.SECURITY_PATCH);
                return null;
            case MISREPORTED:
                List<String> headers = new ArrayList<>(Arrays.asList(headerKeyValuePairs));
                headers.add(SecurityPatch.SPL_DOWNGRADE_HEADER);
                return headers.toArray(new String[0]);
            default:
                return headerKeyValuePairs;
        }
    }

    private static void checkPayloadMagic(File file, long offset) throws IOException {
        byte[] magic = new byte[PAYLOAD_MAGIC.length];
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(offset);
            raf.readFully(magic);
        }
        if (!Arrays.equals(magic, PAYLOAD_MAGIC)) {
            throw new IOException("Bad payload magic at offset " + offset);
        }
    }

    void reconnect() {
        if (mBound) {
            return;
        }

        mDownloadId = PreferenceManager.getDefaultSharedPreferences(mContext)
                .getString(Constants.PREF_INSTALLING_AB_ID, null);

        mBound = mUpdateEngine.bind(mUpdateEngineCallback);
        if (!mBound) {
            Log.e(TAG, "Could not bind");
        }
    }

    private void installationDone(boolean needsReboot) {
        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .remove(Constants.PREF_INSTALLING_AB_ID)
                .apply();
        if (needsReboot) {
            sNeedsReboot = true;
            Intent intent = new Intent();
            intent.setAction(ACTION_RESTART_PENDING);
            mBroadcastManager.sendBroadcast(intent);

            Utils.cleanupDownloadsDir(mContext);
        }
    }
}

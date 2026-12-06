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
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import org.neoteric.ota.download.DownloadClient;
import org.neoteric.ota.download.PartialDownload;
import org.neoteric.ota.misc.Utils;
import org.neoteric.ota.model.Update;
import org.neoteric.ota.model.UpdateInfo;
import org.neoteric.ota.model.UpdateStatus;
import org.neoteric.ota.util.PackageVerifier;

import java.io.File;
import java.io.IOException;
import java.util.Objects;

public class UpdaterController {

    public static final String ACTION_DOWNLOAD_PROGRESS = "action_download_progress";
    public static final String ACTION_INSTALL_PROGRESS = "action_install_progress";
    public static final String ACTION_UPDATE_REMOVED = "action_update_removed";
    public static final String ACTION_UPDATE_STATUS = "action_update_status_change";
    public static final String ACTION_NETWORK_UNAVAILABLE = "action_network_unavailable";
    public static final String EXTRA_STATUS = "extra_status";

    private static final int MAX_REPORT_INTERVAL_MS = 1000;
    private static final long MIN_FREE_BYTES = 512L * 1024 * 1024;

    @SuppressLint("StaticFieldLeak")
    private static UpdaterController sUpdaterController;

    private final String TAG = "UpdaterController";
    private final Context mContext;
    private final LocalBroadcastManager mBroadcastManager;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final DownloadInfo mDownloadInfo = new DownloadInfo();
    private final InstallInfo mInstallInfo = new InstallInfo();

    private final PowerManager.WakeLock mWakeLock;
    private final File mDownloadRoot;

    private volatile boolean mVerifyingUpdate = false;
    private final DownloadEntry mDownloadEntry = new DownloadEntry();

    private UpdaterController(Context context) {
        mBroadcastManager = LocalBroadcastManager.getInstance(context);
        mDownloadRoot = Utils.getDownloadPath();
        PowerManager powerManager = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        mWakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Updates:UpdaterController");
        mWakeLock.setReferenceCounted(false);
        mContext = context.getApplicationContext();
    }

    public static synchronized UpdaterController getInstance(Context context) {
        if (sUpdaterController == null) {
            sUpdaterController = new UpdaterController(context);
        }
        return sUpdaterController;
    }

    void notifyUpdateChange(UpdateStatus status) {
        mMainHandler.post(() -> {
            Intent intent = new Intent();
            intent.setAction(ACTION_UPDATE_STATUS);
            intent.putExtra(EXTRA_STATUS, status);
            mBroadcastManager.sendBroadcast(intent);
        });
    }

    public void notifyNetworkUnavailable() {
        mMainHandler.post(() -> {
            Intent intent = new Intent();
            intent.setAction(ACTION_NETWORK_UNAVAILABLE);
            mBroadcastManager.sendBroadcast(intent);
        });
    }

    private void notifyUpdateDelete() {
        mMainHandler.post(() -> {
            Intent intent = new Intent();
            intent.setAction(ACTION_UPDATE_REMOVED);
            mBroadcastManager.sendBroadcast(intent);
        });
    }

    private void notifyDownloadProgress() {
        Intent intent = new Intent();
        intent.setAction(ACTION_DOWNLOAD_PROGRESS);
        mBroadcastManager.sendBroadcast(intent);
    }

    void notifyInstallProgress() {
        Intent intent = new Intent();
        intent.setAction(ACTION_INSTALL_PROGRESS);
        mBroadcastManager.sendBroadcast(intent);
    }

    private void tryReleaseWakelock() {
        if (!hasActiveDownloads() && !mVerifyingUpdate && mWakeLock.isHeld()) {
            mWakeLock.release();
        }
    }

    private void addDownloadClient(DownloadEntry entry, DownloadClient downloadClient) {
        if (entry.mDownloadClient != null) {
            return;
        }
        entry.mDownloadClient = downloadClient;
    }

    private void removeDownloadClient(DownloadEntry entry) {
        if (entry.mDownloadClient == null) {
            return;
        }
        entry.mDownloadClient = null;
    }

    private DownloadClient.DownloadCallback getDownloadCallback() {
        return new DownloadClient.DownloadCallback() {

            @Override
            public void onResponse(DownloadClient.Headers headers) {
                if (mDownloadEntry.mUpdate == null) return;
                String contentLength = headers.get("Content-Length");
                if (contentLength != null) {
                    try {
                        long size = Long.parseLong(contentLength);
                        if (size > 0 && mDownloadEntry.mUpdate.getFileSize() != size) {
                            mDownloadEntry.mUpdate.setFileSize(size);
                        }
                    } catch (NumberFormatException e) {
                        Log.e(TAG, "Could not parse content-length: " + contentLength);
                    }
                }
                mDownloadEntry.mUpdate.setVerificationFailure(null);
                mDownloadEntry.mUpdate.setStatus(UpdateStatus.DOWNLOADING);
                Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.DOWNLOADING);
                notifyUpdateChange(UpdateStatus.DOWNLOADING);
            }

            @Override
            public void onSuccess() {
                Log.d(TAG, "Download complete");
                if (mDownloadEntry.mUpdate == null) {
                    removeDownloadClient(mDownloadEntry);
                    tryReleaseWakelock();
                    return;
                }
                mDownloadEntry.mUpdate.setStatus(UpdateStatus.VERIFYING);
                removeDownloadClient(mDownloadEntry);
                verifyUpdateAsync();
                notifyUpdateChange(UpdateStatus.VERIFYING);
                tryReleaseWakelock();
            }

            @Override
            public void onFailure(boolean cancelled) {
                removeDownloadClient(mDownloadEntry);
                if (cancelled) {
                    Log.d(TAG, "Download cancelled/paused");
                } else {
                    Log.e(TAG, "Download failed; keeping verified partial parts for resume");
                    if (mDownloadEntry.mUpdate != null) {
                        File file = mDownloadEntry.mUpdate.getFile();
                        if (file != null && PartialDownload.exists(file)) {
                            long downloaded = PartialDownload.downloadedBytes(file);
                            long total = mDownloadEntry.mUpdate.getFileSize();
                            mDownloadInfo.setBytesDownloaded(downloaded);
                            if (total > 0) {
                                mDownloadInfo.setProgress(Math.round(downloaded * 100f / total));
                            }
                            Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.DOWNLOADING);
                        }
                        mDownloadInfo.setEta(0);
                        mDownloadInfo.setSpeed(0);
                        mDownloadEntry.mUpdate.setStatus(UpdateStatus.DOWNLOAD_ERROR);
                    }
                    notifyUpdateChange(UpdateStatus.DOWNLOAD_ERROR);
                }
                tryReleaseWakelock();
            }
        };
    }

    private DownloadClient.ProgressListener getProgressListener() {
        return new DownloadClient.ProgressListener() {
            private long mLastUpdate = 0;
            private int mProgress = -1;

            @Override
            public void update(long bytesRead, long contentLength, long speed, long eta) {
                if (mDownloadEntry.mUpdate == null) return;
                if (contentLength <= 0) {
                    if (mDownloadEntry.mUpdate.getFileSize() <= 0) {
                        return;
                    } else {
                        contentLength = mDownloadEntry.mUpdate.getFileSize();
                    }
                }
                if (contentLength <= 0) {
                    return;
                }
                final long now = SystemClock.elapsedRealtime();
                int progress = Math.round(bytesRead * 100f / contentLength);
                if (progress != mProgress || now - mLastUpdate > MAX_REPORT_INTERVAL_MS) {
                    mProgress = progress;
                    mLastUpdate = now;
                    mDownloadInfo.setBytesDownloaded(bytesRead);
                    mDownloadInfo.setProgress(progress);
                    mDownloadInfo.setSpeed(speed);
                    mDownloadInfo.setEta(eta);
                    notifyDownloadProgress();
                }
            }
        };
    }

    public DownloadInfo getDownloadInfo() {
        return mDownloadInfo;
    }

    public InstallInfo getInstallInfo() {
        return mInstallInfo;
    }

    @SuppressLint({"SetWorldReadable", "WakelockTimeout"})
    private void verifyUpdateAsync() {
        if (mVerifyingUpdate) {
            return;
        }
        mVerifyingUpdate = true;
        mWakeLock.acquire();
        new Thread(() -> {
            try {
                Update update = mDownloadEntry.mUpdate;
                if (update == null) {
                    return;
                }
                File file = update.getFile();
                PackageVerifier.Result result = PackageVerifier.verify(
                        file,
                        update.getFileSize(),
                        update.getSha256(),
                        update.getHash(),
                        true,
                        Utils.getDeviceNames()
                );

                UpdateStatus status;
                if (result.isVerified()) {
                    if (file != null) {
                        //noinspection ResultOfMethodCallIgnored
                        file.setReadable(true, false);
                    }
                    update.setVerificationFailure(null);
                    Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.VERIFIED);
                    status = UpdateStatus.VERIFIED;
                } else {
                    PackageVerifier.Failure failure = result.getFailure();
                    update.setVerificationFailure(failure);
                    if (failure != null && failure.getKeepsPackage() && file != null && PartialDownload.exists(file)) {
                        long downloaded = PartialDownload.downloadedBytes(file);
                        mDownloadInfo.setBytesDownloaded(downloaded);
                        if (update.getFileSize() > 0) {
                            mDownloadInfo.setProgress(Math.round(downloaded * 100f / update.getFileSize()));
                        }
                        Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.DOWNLOADING);
                        status = UpdateStatus.DOWNLOAD_ERROR;
                    } else {
                        if (file != null) {
                            PartialDownload.deleteQuietly(file);
                        }
                        Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.UNKNOWN);
                        resetDownloadInfo();
                        status = UpdateStatus.VERIFICATION_FAILED;
                    }
                }
                update.setStatus(status);
                mVerifyingUpdate = false;
                notifyUpdateChange(status);
            } finally {
                mVerifyingUpdate = false;
                tryReleaseWakelock();
            }
        }, "UpdaterVerify").start();
    }

    public void addUpdate(final UpdateInfo updateInfo) {
        if (mDownloadEntry.isValid()) {
            Update existing = mDownloadEntry.mUpdate;
            if (Objects.equals(existing.getDownloadId(), updateInfo.getDownloadId())
                    && (isDownloading() || isVerifyingUpdate() || isInstallingUpdate()
                    || existing.getStatus() == UpdateStatus.VERIFIED
                    || existing.getStatus() == UpdateStatus.PAUSED
                    || existing.getStatus() == UpdateStatus.DOWNLOAD_ERROR)) {
                Log.d(TAG, "Updating metadata for active download " + updateInfo.getDownloadId());
                existing.setDownloadUrl(updateInfo.getDownloadUrl());
                existing.setVersion(updateInfo.getVersion());
                existing.setOsPatchLevel(updateInfo.getOsPatchLevel());
                existing.setOsSdkLevel(updateInfo.getOsSdkLevel());
                existing.setMaintainer(updateInfo.getMaintainer());
                existing.setTelegram(updateInfo.getTelegram());
                existing.setDonate(updateInfo.getDonate());
                existing.setForum(updateInfo.getForum());
                existing.setChangelogUrl(updateInfo.getChangelogUrl());
                return;
            }
            Log.d(TAG, "Replacing update (" + existing.getDownloadId() + " -> " + updateInfo.getDownloadId() + ")");
        } else {
            Log.d(TAG, "Adding download: " + updateInfo.getDownloadId());
        }

        Update update = new Update(updateInfo);
        mDownloadEntry.setUpdate(update);
        File destination = update.getFile() != null
                ? update.getFile()
                : new File(mDownloadRoot, update.getName());

        int persistent = Utils.getPersistentStatus(mContext);
        if (persistent == UpdateStatus.Persistent.VERIFIED) {
            if (destination.exists()) {
                update.setFile(destination);
                if ((Utils.isABDevice() && isInstallingABUpdate())
                        || Update.LOCAL_ID.equals(update.getDownloadId())) {
                    update.setStatus(UpdateStatus.INSTALLING);
                } else {
                    update.setStatus(UpdateStatus.VERIFYING);
                    verifyUpdateAsync();
                    notifyUpdateChange(UpdateStatus.VERIFYING);
                    return;
                }
            } else {
                update.setStatus(UpdateStatus.UNKNOWN);
                Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.UNKNOWN);
            }
        } else if ((persistent == UpdateStatus.Persistent.DOWNLOADING
                || persistent == UpdateStatus.Persistent.STARTING_DOWNLOAD) && isDownloading()) {
            update.setFile(destination);
            update.setStatus(persistent == UpdateStatus.Persistent.STARTING_DOWNLOAD
                    ? UpdateStatus.STARTING : UpdateStatus.DOWNLOADING);
        } else if (PartialDownload.exists(destination)) {
            update.setFile(destination);
            if (destination.exists() && update.getFileSize() > 0
                    && destination.length() >= update.getFileSize()) {
                update.setStatus(UpdateStatus.VERIFYING);
                verifyUpdateAsync();
                notifyUpdateChange(UpdateStatus.VERIFYING);
                return;
            } else {
                long downloaded = PartialDownload.downloadedBytes(destination);
                if (downloaded > 0) {
                    mDownloadInfo.setBytesDownloaded(downloaded);
                    if (update.getFileSize() > 0) {
                        mDownloadInfo.setProgress(Math.round(downloaded * 100f / update.getFileSize()));
                    }
                    Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.DOWNLOADING);
                    update.setStatus(UpdateStatus.PAUSED);
                } else {
                    update.setStatus(UpdateStatus.UNKNOWN);
                    Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.UNKNOWN);
                }
            }
        } else {
            update.setStatus(UpdateStatus.UNKNOWN);
            Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.UNKNOWN);
        }
        notifyUpdateChange(update.getStatus());
    }

    private void resetDownloadInfo() {
        mDownloadInfo.setProgress(0);
        mDownloadInfo.setEta(0);
        mDownloadInfo.setSpeed(0);
        mDownloadInfo.setBytesDownloaded(0);
    }

    private boolean hasRoomForDownload(Update update, File destination) {
        if (!mDownloadRoot.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mDownloadRoot.mkdirs();
        }
        long downloaded = destination != null ? PartialDownload.downloadedBytes(destination) : 0;
        long remaining = update.getFileSize() - downloaded;
        if (remaining <= 0) {
            return true;
        }
        return mDownloadRoot.getUsableSpace() >= remaining + MIN_FREE_BYTES;
    }

    @SuppressLint("WakelockTimeout")
    public void startDownload() {
        if (isDownloading() || isVerifyingUpdate()) {
            Log.d(TAG, "Already downloading or verifying");
            return;
        }
        if (mDownloadEntry.mUpdate == null) return;

        if (!mDownloadRoot.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mDownloadRoot.mkdirs();
        }

        File destination = new File(mDownloadRoot, mDownloadEntry.mUpdate.getName());
        if (PartialDownload.exists(destination)) {
            Log.i(TAG, "Found existing partial/complete package for " + destination.getName() + ", resuming");
            mDownloadEntry.mUpdate.setFile(destination);
            resumeDownload();
            return;
        }

        if (!hasRoomForDownload(mDownloadEntry.mUpdate, destination)) {
            Log.e(TAG, "Not enough free space to download " + mDownloadEntry.mUpdate.getName());
            mDownloadEntry.mUpdate.setVerificationFailure(PackageVerifier.Failure.NO_SPACE);
            mDownloadEntry.mUpdate.setStatus(UpdateStatus.DOWNLOAD_ERROR);
            notifyUpdateChange(UpdateStatus.DOWNLOAD_ERROR);
            return;
        }

        Log.d(TAG, "Starting download: " + mDownloadEntry.mUpdate.getDownloadUrl());
        resetDownloadInfo();
        Utils.cleanupDownloadsDirExcept(destination);
        mDownloadEntry.mUpdate.setFile(destination);
        mDownloadEntry.mUpdate.setVerificationFailure(null);

        DownloadClient downloadClient;
        try {
            downloadClient = new DownloadClient.Builder()
                    .setUrl(mDownloadEntry.mUpdate.getDownloadUrl())
                    .setDestination(mDownloadEntry.mUpdate.getFile())
                    .setDownloadCallback(getDownloadCallback())
                    .setProgressListener(getProgressListener())
                    .setUseDuplicateLinks(true)
                    .build();
        } catch (IOException exception) {
            Log.e(TAG, "Could not build download client", exception);
            mDownloadEntry.mUpdate.setStatus(UpdateStatus.DOWNLOAD_ERROR);
            notifyUpdateChange(UpdateStatus.DOWNLOAD_ERROR);
            return;
        }
        addDownloadClient(mDownloadEntry, downloadClient);
        Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.STARTING_DOWNLOAD);
        mDownloadEntry.mUpdate.setStatus(UpdateStatus.STARTING);
        notifyUpdateChange(UpdateStatus.STARTING);
        downloadClient.start();
        mWakeLock.acquire();
    }

    public void setStatus(UpdateStatus status) {
        if (mDownloadEntry.mUpdate != null) {
            mDownloadEntry.mUpdate.setStatus(status);
        }
    }

    @SuppressLint("WakelockTimeout")
    public void resumeDownload() {
        if (isDownloading() || isVerifyingUpdate()) {
            Log.d(TAG, "Already downloading or verifying");
            return;
        }
        if (mDownloadEntry.mUpdate == null) return;

        if (!mDownloadRoot.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mDownloadRoot.mkdirs();
        }

        File file = mDownloadEntry.mUpdate.getFile();
        if (file == null) {
            file = new File(mDownloadRoot, mDownloadEntry.mUpdate.getName());
            mDownloadEntry.mUpdate.setFile(file);
        }

        if (!PartialDownload.exists(file)) {
            Log.w(TAG, "No partial files exist for " + file + ", starting fresh download");
            startDownload();
            return;
        }

        mDownloadEntry.mUpdate.setVerificationFailure(null);

        if (file.exists() && mDownloadEntry.mUpdate.getFileSize() > 0
                && file.length() >= mDownloadEntry.mUpdate.getFileSize()) {
            Log.d(TAG, "File already downloaded, starting verification");
            mDownloadEntry.mUpdate.setStatus(UpdateStatus.VERIFYING);
            verifyUpdateAsync();
            notifyUpdateChange(UpdateStatus.VERIFYING);
            return;
        }

        if (!hasRoomForDownload(mDownloadEntry.mUpdate, file)) {
            Log.e(TAG, "Not enough free space to resume " + mDownloadEntry.mUpdate.getName());
            mDownloadEntry.mUpdate.setVerificationFailure(PackageVerifier.Failure.NO_SPACE);
            mDownloadEntry.mUpdate.setStatus(UpdateStatus.DOWNLOAD_ERROR);
            notifyUpdateChange(UpdateStatus.DOWNLOAD_ERROR);
            return;
        }

        Log.d(TAG, "Resuming download for " + file.getName());
        DownloadClient downloadClient;
        try {
            downloadClient = new DownloadClient.Builder()
                    .setUrl(mDownloadEntry.mUpdate.getDownloadUrl())
                    .setDestination(file)
                    .setDownloadCallback(getDownloadCallback())
                    .setProgressListener(getProgressListener())
                    .setUseDuplicateLinks(true)
                    .build();
        } catch (IOException exception) {
            Log.e(TAG, "Could not build download client", exception);
            mDownloadEntry.mUpdate.setStatus(UpdateStatus.DOWNLOAD_ERROR);
            notifyUpdateChange(UpdateStatus.DOWNLOAD_ERROR);
            return;
        }
        addDownloadClient(mDownloadEntry, downloadClient);
        Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.STARTING_DOWNLOAD);
        mDownloadEntry.mUpdate.setStatus(UpdateStatus.STARTING);
        notifyUpdateChange(UpdateStatus.STARTING);
        downloadClient.resume();
        mWakeLock.acquire();
    }

    public boolean pauseDownload() {
        if (mDownloadEntry.mUpdate == null) return false;
        if (!isDownloading()) {
            Log.d(TAG, "Not downloading");
            return false;
        }
        Log.d(TAG, "Pausing download");
        mDownloadEntry.mDownloadClient.cancel();
        removeDownloadClient(mDownloadEntry);
        File file = mDownloadEntry.mUpdate.getFile();
        if (file != null && PartialDownload.exists(file)) {
            long downloaded = PartialDownload.downloadedBytes(file);
            mDownloadInfo.setBytesDownloaded(downloaded);
            if (mDownloadEntry.mUpdate.getFileSize() > 0) {
                mDownloadInfo.setProgress(Math.round(downloaded * 100f / mDownloadEntry.mUpdate.getFileSize()));
            }
        }
        Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.DOWNLOADING);
        mDownloadEntry.mUpdate.setStatus(UpdateStatus.PAUSED);
        mDownloadInfo.setEta(0);
        mDownloadInfo.setSpeed(0);
        notifyUpdateChange(UpdateStatus.PAUSED);
        tryReleaseWakelock();
        return true;
    }

    public void removeUpdate(boolean cleanupLocalOnly) {
        Utils.setPersistentStatus(mContext, UpdateStatus.Persistent.UNKNOWN);
        resetDownloadInfo();
        Utils.cleanupDownloadsDir(mContext);
        if (!cleanupLocalOnly) {
            mDownloadEntry.mUpdate = null;
        }
    }

    public void removeUpdateAndNotify() {
        removeUpdate(false);
        notifyUpdateDelete();
        notifyUpdateChange(UpdateStatus.UNKNOWN);
    }

    public Update getCurrentUpdate() {
        return mDownloadEntry.mUpdate;
    }

    public boolean isDownloading() {
        return mDownloadEntry.isValid() && hasActiveDownloads();
    }

    public boolean hasActiveDownloads() {
        return mDownloadEntry.mDownloadClient != null;
    }

    public boolean isVerifyingUpdate() {
        return mVerifyingUpdate;
    }

    public boolean isInstallingUpdate() {
        return UpdateInstaller.isInstalling() || ABUpdateInstaller.isInstallingUpdate(mContext);
    }

    public boolean isInstallingABUpdate() {
        return ABUpdateInstaller.isInstallingUpdate(mContext);
    }

    private class DownloadEntry {
        Update mUpdate;
        DownloadClient mDownloadClient;

        private DownloadEntry() {
        }

        private void setUpdate(Update update) {
            mUpdate = update;
        }

        private boolean isValid() {
            return mUpdate != null;
        }
    }

    public class DownloadInfo {
        long eta;
        long speed;
        long bytesDownloaded;
        int progress;

        public DownloadInfo() {
        }

        public long getEta() {
            return eta;
        }

        public void setEta(long eta) {
            this.eta = eta;
        }

        public long getSpeed() {
            return speed;
        }

        public void setSpeed(long speed) {
            this.speed = speed;
        }

        public long getBytesDownloaded() {
            return bytesDownloaded;
        }

        public void setBytesDownloaded(long bytesDownloaded) {
            this.bytesDownloaded = bytesDownloaded;
        }

        public int getProgress() {
            return progress;
        }

        public void setProgress(int progress) {
            this.progress = progress;
        }
    }

    public class InstallInfo {
        int progress;
        boolean finalizing;

        public InstallInfo() {
        }

        public int getProgress() {
            return progress;
        }

        public void setProgress(int progress) {
            this.progress = progress;
        }

        public boolean isFinalizing() {
            return finalizing;
        }

        public void setFinalizing(boolean finalizing) {
            this.finalizing = finalizing;
        }
    }
}

/*
 * Copyright (C) 2017-2022 The LineageOS Project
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
package org.neoteric.ota;

import static org.neoteric.ota.model.UpdateStatus.UNKNOWN;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.CheckBox;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.preference.PreferenceManager;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.airbnb.lottie.LottieAnimationView;
import com.airbnb.lottie.LottieProperty;
import com.airbnb.lottie.model.KeyPath;
import com.airbnb.lottie.value.LottieValueCallback;
import com.google.android.material.snackbar.Snackbar;

import org.json.JSONException;
import org.neoteric.ota.UpdatesFragment.UpdateListener;
import org.neoteric.ota.controller.ABUpdateInstaller;
import org.neoteric.ota.controller.UpdaterController;
import org.neoteric.ota.controller.UpdaterService;
import org.neoteric.ota.download.DownloadClient;
import org.neoteric.ota.misc.Constants;
import org.neoteric.ota.misc.Utils;
import org.neoteric.ota.model.Update;
import org.neoteric.ota.model.UpdateInfo;
import org.neoteric.ota.model.UpdateStatus;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

public class UpdatesActivity extends UpdatesListActivity implements UpdateListener {

    private static final String TAG = "UpdatesActivity";

    public static final String ACTION_START_DOWNLOAD_WITH_WARNING = "action_start_download_with_warning";

    public static final String ACTION_SHOW_SNACKBAR = "action_show_snackbar";
    public static final String EXTRA_SNACKBAR_TEXT = "extra_snackbar_text";

    public static final String ACTION_EXPORT_UPDATE = "action_export_update";
    public static final String EXTRA_UPDATE_NAME = "extra_snackbar_text";
    public static final String EXTRA_UPDATE_FILE = "extra_update_file";

    private String mExportUpdateName;
    private File mExportUpdateFile;

    private UpdaterService mUpdaterService;
    private BroadcastReceiver mBroadcastReceiver;

    private UpdatesFragment mUpdatesFragment;

    private SwipeRefreshLayout mSwipeRefresh;
    private UpdateStatus mUpdateStatus;
    private boolean mRefreshButtonEnabled;

    private LottieAnimationView noNewUpdatesAnimation;

    private final ServiceConnection mConnection = new ServiceConnection() {

        @Override
        public void onServiceConnected(ComponentName className, IBinder service) {
            UpdaterService.LocalBinder binder = (UpdaterService.LocalBinder) service;
            mUpdaterService = binder.getService();
            getUpdatesList();
        }

        @Override
        public void onServiceDisconnected(ComponentName componentName) {
            mUpdaterService = null;
            mUpdatesFragment.refreshUpdaterPref();
        }
    };

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions, int[] grantResults) {
        if (grantResults.length > 0 &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED &&
                requestCode == ExportUpdateService.EXPORT_STATUS_PERMISSION_REQUEST_CODE) {
            exportUpdate();
        }
    }

    private void updateRefreshButtonState(boolean enabled) {
        mRefreshButtonEnabled = enabled;
        invalidateOptionsMenu();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_updates);

        if (ABUpdateInstaller.needsReboot()) {
            return;
        }

        mUpdatesFragment = new UpdatesFragment();
        getSupportFragmentManager().beginTransaction()
                .replace(R.id.updater_view, mUpdatesFragment)
                .commit();

        mBroadcastReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (UpdaterController.ACTION_UPDATE_STATUS.equals(intent.getAction())) {
                    UpdateStatus status = (UpdateStatus) intent.getSerializableExtra(UpdaterController.EXTRA_STATUS);
                    handleStatusChange(status);
                    mUpdatesFragment.refreshUpdaterPref();
                } else if (UpdaterController.ACTION_NETWORK_UNAVAILABLE.equals(intent.getAction())) {
                    showSnackbar(R.string.snack_download_failed, Snackbar.LENGTH_LONG);
                } else if (UpdaterController.ACTION_DOWNLOAD_PROGRESS.equals(intent.getAction()) ||
                        UpdaterController.ACTION_INSTALL_PROGRESS.equals(intent.getAction())) {
                    mUpdatesFragment.refreshUpdaterPref();
                } else if (UpdaterController.ACTION_UPDATE_REMOVED.equals(intent.getAction())) {
                    hideUpdates();
                    downloadUpdatesList(false);
                } else if (ExportUpdateService.ACTION_EXPORT_STATUS.equals(intent.getAction())) {
                    int status = intent.getIntExtra(ExportUpdateService.EXTRA_EXPORT_STATUS, -1);
                    handleExportStatusChanged(status);
                } else if (ABUpdateInstaller.ACTION_RESTART_PENDING.equals(intent.getAction())) {
                    hideUpdates();
                    showRestartPendingDialog();
                } else if (ACTION_START_DOWNLOAD_WITH_WARNING.equals(intent.getAction())) {
                    startDownloadWithWarning();
                } else if (ACTION_SHOW_SNACKBAR.equals(intent.getAction())) {
                    showSnackbar(intent.getStringExtra(EXTRA_SNACKBAR_TEXT), Snackbar.LENGTH_LONG);
                } else if (ACTION_EXPORT_UPDATE.equals(intent.getAction())) {
                    mExportUpdateName = intent.getStringExtra(EXTRA_UPDATE_NAME);
                    mExportUpdateFile = (File) intent.getSerializableExtra(EXTRA_UPDATE_FILE);
                    exportUpdate();
                }
            }
        };

        noNewUpdatesAnimation = findViewById(R.id.no_new_updates_animation);
        updateLottieColor(noNewUpdatesAnimation);

        setupRefreshComponents();
        refreshAnimationStart();
    }

    private void showRestartPendingDialog() {
        new AlertDialog.Builder(UpdatesActivity.this, R.style.AppTheme_AlertDialogStyle)
                .setTitle(R.string.reboot_needed_dialog_title)
                .setMessage(R.string.reboot_needed_dialog_summary)
                .setPositiveButton(R.string.reboot, (dialog, which) -> Utils.rebootDevice(UpdatesActivity.this))
                .setNegativeButton(android.R.string.cancel, null)
                .setCancelable(false)
                .setOnDismissListener(dialog -> finish()).show();
    }

    private void handleExportStatusChanged(int status) {
        switch (status) {
            case ExportUpdateService.EXPORT_STATUS_RUNNING:
                showSnackbar(R.string.dialog_export_title, Snackbar.LENGTH_SHORT);
                break;
            case ExportUpdateService.EXPORT_STATUS_ALREADY_RUNNING:
                showSnackbar(R.string.toast_already_exporting, Snackbar.LENGTH_SHORT);
                break;
            case ExportUpdateService.EXPORT_STATUS_SUCCESS:
                showSnackbar(R.string.notification_export_success, Snackbar.LENGTH_SHORT);
                break;
            case ExportUpdateService.EXPORT_STATUS_FAILED:
                showSnackbar(R.string.notification_export_fail, Snackbar.LENGTH_SHORT);
                break;
            default:
                break;
        }
    }

    private void setupRefreshComponents() {
        mSwipeRefresh = findViewById(R.id.swiperefresh);
        mSwipeRefresh.setEnabled(false);
        updateRefreshButtonState(false);
    }

    @Override
    public void onStart() {
        super.onStart();
        try {
            Intent intent = new Intent(this, UpdaterService.class);
            startService(intent);
            if (ABUpdateInstaller.needsReboot()) {
                showRestartPendingDialog();
                return;
            }
            bindService(intent, mConnection, Context.BIND_AUTO_CREATE);
        } catch (IllegalStateException ignored) {
        }
        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(UpdaterController.ACTION_UPDATE_STATUS);
        intentFilter.addAction(UpdaterController.ACTION_DOWNLOAD_PROGRESS);
        intentFilter.addAction(UpdaterController.ACTION_INSTALL_PROGRESS);
        intentFilter.addAction(UpdaterController.ACTION_UPDATE_REMOVED);
        intentFilter.addAction(UpdaterController.ACTION_NETWORK_UNAVAILABLE);
        intentFilter.addAction(ExportUpdateService.ACTION_EXPORT_STATUS);
        intentFilter.addAction(ABUpdateInstaller.ACTION_RESTART_PENDING);
        intentFilter.addAction(ACTION_START_DOWNLOAD_WITH_WARNING);
        intentFilter.addAction(ACTION_SHOW_SNACKBAR);
        intentFilter.addAction(ACTION_EXPORT_UPDATE);
        LocalBroadcastManager.getInstance(this).registerReceiver(mBroadcastReceiver, intentFilter);
    }

    @Override
    public void onStop() {
        LocalBroadcastManager.getInstance(this).unregisterReceiver(mBroadcastReceiver);
        if (mUpdaterService != null) {
            unbindService(mConnection);
        }
        super.onStop();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_toolbar, menu);
        MenuItem refreshButton = menu.findItem(R.id.menu_refresh);
        refreshButton.getIcon().mutate().setAlpha(mRefreshButtonEnabled ? 255 : 130);
        refreshButton.setEnabled(mRefreshButtonEnabled);
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.menu_refresh) {
            downloadUpdatesList(true);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void addedUpdate() {
        showUpdates(false);
        Utils.triggerUpdate(this);
    }

    @Override
    public void importDisabled() {
        showSnackbar(R.string.local_update_import_disabled, Snackbar.LENGTH_LONG);
    }

    @Override
    public void importFailed() {
        showSnackbar(R.string.local_update_import_failure, Snackbar.LENGTH_LONG);
    }

    private void hideUpdates() {
        findViewById(R.id.no_new_updates_view).setVisibility(View.VISIBLE);
        mUpdatesFragment.hideUpdaterPref();
        mUpdatesFragment.showChangelog(false);
    }

    private void updateLottieColor(LottieAnimationView animationView) {
        if (animationView == null) return;

        int accentColor = ContextCompat.getColor(this, R.color.theme_accent);

        animationView.addValueCallback(
                new KeyPath("**"),
                LottieProperty.COLOR,
                new LottieValueCallback<>(accentColor)
        );

        TypedValue typedValue = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.textColorPrimaryInverse, typedValue, true);
        int tickColor = ContextCompat.getColor(this, typedValue.resourceId);

        animationView.addValueCallback(
                new KeyPath("tick Outlines", "**"),
                LottieProperty.STROKE_COLOR,
                new LottieValueCallback<>(tickColor)
        );
    }

    private void showUpdates(boolean showChangelog) {
        if (ABUpdateInstaller.needsReboot()) {
            return;
        }

        Update currentUpdate = mUpdaterService != null
                ? mUpdaterService.getUpdaterController().getCurrentUpdate()
                : null;

        if (currentUpdate == null || currentUpdate.getStatus() == UpdateStatus.INSTALLATION_FAILED
                || currentUpdate.getStatus() == UpdateStatus.DELETED
                || (!Update.LOCAL_ID.equals(currentUpdate.getDownloadId()) && !Utils.isCompatible(currentUpdate))) {
            hideUpdates();
            return;
        }

        findViewById(R.id.no_new_updates_view).setVisibility(View.GONE);
        mUpdatesFragment.setDownloadId(currentUpdate.getDownloadId());
        mUpdatesFragment.updateCardPrefs();
        mUpdatesFragment.showUpdaterPref();
        mUpdatesFragment.showChangelog(showChangelog && !Update.LOCAL_ID.equals(currentUpdate.getDownloadId()));
    }

    private void loadUpdatesList(File jsonFile, boolean manualRefresh)
            throws IOException, JSONException {
        Log.d(TAG, "Adding remote updates");
        UpdaterController controller = mUpdaterService.getUpdaterController();

        final Update currUpdate = controller.getCurrentUpdate();
        if (currUpdate != null && currUpdate.getDownloadId().equals(Update.LOCAL_ID)) {
            if (currUpdate.getStatus() != UpdateStatus.INSTALLATION_FAILED) {
                showUpdates(false);
                return;
            } else {
                controller.removeUpdate(false);
            }
        }

        UpdateInfo newUpdate = Utils.parseJson(jsonFile, true, this);
        boolean updateAvailable = newUpdate != null;
        if (updateAvailable) {
            controller.addUpdate(newUpdate);
        } else {
            final Update currentUpdate = controller.getCurrentUpdate();
            if (currentUpdate != null && !currentUpdate.getDownloadId().equals(Update.LOCAL_ID)) {
                controller.removeUpdate(false);
            }
        }

        if (manualRefresh) {
            showSnackbar(
                    updateAvailable ? R.string.update_found_notification : R.string.snack_no_updates_found,
                    Snackbar.LENGTH_SHORT);
        }

        if (updateAvailable) {
            showUpdates(true);
        } else {
            hideUpdates();
        }
    }

    private void getUpdatesList() {
        UpdaterController controller = mUpdaterService != null ? mUpdaterService.getUpdaterController() : null;
        Update currentUpdate = controller != null ? controller.getCurrentUpdate() : null;
        if (currentUpdate != null && Update.LOCAL_ID.equals(currentUpdate.getDownloadId())) {
            if (currentUpdate.getStatus() != UpdateStatus.INSTALLATION_FAILED) {
                showUpdates(false);
                refreshAnimationStop();
                return;
            } else {
                controller.removeUpdate(false);
            }
        }

        File jsonFile = Utils.getCachedUpdateList(this);
        if (jsonFile.exists()) {
            try {
                loadUpdatesList(jsonFile, false);
                Log.d(TAG, "Cached list parsed");
            } catch (IOException | JSONException e) {
                Log.e(TAG, "Error while parsing json list", e);
                hideUpdates();
            }
        }

        if (controller != null && (controller.isDownloading()
                || controller.isVerifyingUpdate()
                || controller.isInstallingUpdate())) {
            refreshAnimationStop();
            return;
        }
        downloadUpdatesList(false);
    }

    private void processNewJson(File json, File jsonNew, boolean manualRefresh) {
        try {
            loadUpdatesList(jsonNew, manualRefresh);
            if (json.exists() && Utils.checkForNewUpdates(json, jsonNew, false, this)) {
                UpdatesCheckReceiver.updateRepeatingUpdatesCheck(this);
            }
            UpdatesCheckReceiver.cancelUpdatesCheck(this);
            if (!jsonNew.renameTo(json)) {
                //noinspection ResultOfMethodCallIgnored
                jsonNew.delete();
            }
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Could not read json", e);
            showSnackbar(R.string.snack_updates_check_failed, Snackbar.LENGTH_LONG);
            hideUpdates();
        }
    }

    private void downloadUpdatesList(final boolean manualRefresh) {
        List<String> urls = Utils.getJsonUrls(this);
        if (urls.isEmpty()) {
            refreshAnimationStop();
            return;
        }
        refreshAnimationStart();
        downloadUpdatesListAttempt(urls, 0, manualRefresh);
    }

    private void downloadUpdatesListAttempt(final List<String> urls, final int index,
                                            final boolean manualRefresh) {
        final File jsonFile = Utils.getCachedUpdateList(this);
        final File jsonFileTmp = new File(jsonFile.getAbsolutePath() + UUID.randomUUID());
        final String url = urls.get(index);
        Log.d(TAG, "Checking " + url);

        DownloadClient.DownloadCallback callback = new DownloadClient.DownloadCallback() {
            @Override
            public void onFailure(final boolean cancelled) {
                //noinspection ResultOfMethodCallIgnored
                jsonFileTmp.delete();
                if (!cancelled && index + 1 < urls.size()) {
                    Log.w(TAG, "Failed checking " + url + ", trying fallback");
                    runOnUiThread(() -> downloadUpdatesListAttempt(urls, index + 1, manualRefresh));
                    return;
                }
                Log.e(TAG, "Could not download updates list from " + url);
                runOnUiThread(() -> {
                    if (!cancelled) {
                        showSnackbar(R.string.snack_updates_check_failed, Snackbar.LENGTH_LONG);
                    }
                    Update currentUpdate = mUpdaterService != null
                            ? mUpdaterService.getUpdaterController().getCurrentUpdate()
                            : null;
                    if (currentUpdate != null && currentUpdate.getStatus() != UpdateStatus.INSTALLATION_FAILED
                            && currentUpdate.getStatus() != UpdateStatus.DELETED
                            && (Update.LOCAL_ID.equals(currentUpdate.getDownloadId()) || Utils.isCompatible(currentUpdate))) {
                        showUpdates(!Update.LOCAL_ID.equals(currentUpdate.getDownloadId()));
                    } else {
                        hideUpdates();
                    }
                    refreshAnimationStop();
                });
            }

            @Override
            public void onResponse(DownloadClient.Headers headers) {
            }

            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    Log.d(TAG, "List downloaded from " + url);
                    processNewJson(jsonFile, jsonFileTmp, manualRefresh);
                    refreshAnimationStop();
                });
            }
        };

        final DownloadClient downloadClient;
        try {
            downloadClient = new DownloadClient.Builder()
                    .setUrl(url)
                    .setDestination(jsonFileTmp)
                    .setDownloadCallback(callback)
                    .build();
        } catch (IOException exception) {
            //noinspection ResultOfMethodCallIgnored
            jsonFileTmp.delete();
            if (index + 1 < urls.size()) {
                downloadUpdatesListAttempt(urls, index + 1, manualRefresh);
                return;
            }
            Log.e(TAG, "Could not build download client", exception);
            showSnackbar(R.string.snack_updates_check_failed, Snackbar.LENGTH_LONG);
            hideUpdates();
            refreshAnimationStop();
            return;
        }
        downloadClient.start();
    }

    private void refreshAnimationStart() {
        if (mSwipeRefresh == null) {
            setupRefreshComponents();
        }
        updateRefreshButtonState(false);
        mSwipeRefresh.setRefreshing(true);
    }

    private void refreshAnimationStop() {
        if (mSwipeRefresh == null) {
            setupRefreshComponents();
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (mSwipeRefresh == null) {
                return;
            }
            mSwipeRefresh.setRefreshing(false);
            handleRefreshButtonState();
        }, 500);
    }

    private void handleStatusChange(UpdateStatus status) {
        Update currentUpdate = mUpdaterService != null
                ? mUpdaterService.getUpdaterController().getCurrentUpdate()
                : null;
        if (currentUpdate != null && Update.LOCAL_ID.equals(currentUpdate.getDownloadId())
                && status == UpdateStatus.INSTALLATION_FAILED) {
            mUpdateStatus = status;
            int msg = currentUpdate.getInstallFailure() != null
                    ? currentUpdate.getInstallFailure().getMessageRes()
                    : R.string.installing_update_error;
            showSnackbar(msg, Snackbar.LENGTH_LONG);
            mUpdaterService.getUpdaterController().removeUpdate(false);
            hideUpdates();
            handleRefreshButtonState();
            return;
        }
        if (mUpdateStatus == status) {
            return;
        }
        if (mUpdateStatus == null) {
            mUpdateStatus = UNKNOWN;
        }
        mUpdateStatus = status;
        handleRefreshButtonState();
        switch (status) {
            case DOWNLOAD_ERROR:
                int dlMsg = (currentUpdate != null && currentUpdate.getVerificationFailure() != null)
                        ? currentUpdate.getVerificationFailure().getMessageRes()
                        : R.string.snack_download_failed;
                showSnackbar(dlMsg, Snackbar.LENGTH_LONG);
                break;
            case VERIFICATION_FAILED:
                int verMsg = (currentUpdate != null && currentUpdate.getVerificationFailure() != null)
                        ? currentUpdate.getVerificationFailure().getMessageRes()
                        : R.string.snack_download_verification_failed;
                showSnackbar(verMsg, Snackbar.LENGTH_LONG);
                break;
            case VERIFIED:
                showSnackbar(R.string.snack_download_verified, Snackbar.LENGTH_LONG);
                break;
            case INSTALLATION_FAILED:
                int instMsg = (currentUpdate != null && currentUpdate.getInstallFailure() != null)
                        ? currentUpdate.getInstallFailure().getMessageRes()
                        : R.string.installing_update_error;
                showSnackbar(instMsg, Snackbar.LENGTH_LONG);
                break;
        }
    }

    private void handleRefreshButtonState() {
        if (mUpdateStatus == null) {
            mUpdateStatus = UNKNOWN;
        }
        switch (mUpdateStatus) {
            case UNKNOWN:
            case DOWNLOAD_ERROR:
            case PAUSED:
            case DELETED:
            case VERIFICATION_FAILED:
            case INSTALLATION_FAILED:
                Log.d(TAG, "handleRefreshButtonState, status is: " + mUpdateStatus + ", enabling button");
                updateRefreshButtonState(true);
                break;
            default:
                Log.d(TAG, "handleRefreshButtonState, status is: " + mUpdateStatus + ", disabling button");
                updateRefreshButtonState(false);
        }
    }

    @Override
    public void showSnackbar(int stringId, int duration) {
        Snackbar snack = Snackbar.make(findViewById(R.id.view_snackbar), stringId, duration);
        TextView tv = snack.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        tv.setTextColor(getColor(R.color.text_primary));
        snack.show();
    }

    @Override
    public void showSnackbar(String text, int duration) {
        Snackbar snack = Snackbar.make(findViewById(R.id.view_snackbar), text, duration);
        TextView tv = snack.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        tv.setTextColor(getColor(R.color.text_primary));
        snack.show();
    }

    private void startDownloadWithWarning() {
        UpdaterController updaterController = mUpdaterService.getUpdaterController();
        if (!Utils.isNetworkAvailable(this)) {
            updaterController.notifyNetworkUnavailable();
            return;
        }
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(this);
        boolean warn = preferences.getBoolean(Constants.PREF_METERED_NETWORK_WARNING, true);
        if (!(Utils.isNetworkMetered(this) && warn)) {
            updaterController.startDownload();
            return;
        }

        View checkboxView = LayoutInflater.from(this).inflate(R.layout.checkbox_view, null);
        CheckBox checkbox = checkboxView.findViewById(R.id.checkbox);
        checkbox.setText(R.string.checkbox_metered_network_warning);

        new AlertDialog.Builder(this, R.style.AppTheme_AlertDialogStyle)
                .setTitle(R.string.update_over_metered_network_title)
                .setMessage(R.string.update_over_metered_network_message)
                .setView(checkboxView)
                .setPositiveButton(R.string.action_download,
                        (dialog, which) -> {
                            if (checkbox.isChecked()) {
                                preferences.edit()
                                        .putBoolean(Constants.PREF_METERED_NETWORK_WARNING, false)
                                        .apply();
                                supportInvalidateOptionsMenu();
                            }
                            updaterController.startDownload();
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void exportUpdate() {
        File dest = new File(Utils.getExportPath(), mExportUpdateName);
        Intent intent = new Intent(this, ExportUpdateService.class);
        intent.setAction(ExportUpdateService.ACTION_START_EXPORTING);
        intent.putExtra(ExportUpdateService.EXTRA_SOURCE_FILE, mExportUpdateFile);
        intent.putExtra(ExportUpdateService.EXTRA_DEST_FILE, dest);
        startService(intent);
    }
}

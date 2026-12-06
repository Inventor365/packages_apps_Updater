package org.neoteric.ota;

import static android.provider.OpenableColumns.DISPLAY_NAME;

import android.app.Activity;
import android.app.ProgressDialog;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;
import com.google.android.material.snackbar.Snackbar;

import org.neoteric.ota.controller.UpdaterController;
import org.neoteric.ota.misc.Utils;
import org.neoteric.ota.model.Update;
import org.neoteric.ota.model.UpdateInfo;
import org.neoteric.ota.model.UpdateStatus;
import org.neoteric.ota.prefs.ChangelogPreference;
import org.neoteric.ota.prefs.UpdaterCardPreference;
import org.neoteric.ota.util.OtaMetadataParser;
import org.neoteric.ota.util.PackageVerifier;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class UpdatesFragment extends SettingsBasePreferenceFragment {

    private static final int SELECT_FILE = 1001;
    private static final String TAG = "UpdatesFragment";
    private static final String MIME_ZIP = "application/zip";

    private static final String KEY_UPDATER_PREF = "updater_card";
    private static final String KEY_CHANGELOG = "changelog";
    private static final String KEY_UPDATER_CATEGORY = "updater_cards";
    private static final String KEY_LOCAL_UPDATE = "local_update";
    private static final String KEY_MAINTAINER = "maintainer";
    private static final String KEY_DONATE = "donate";
    private static final String KEY_GROUP = "group";

    private UpdaterCardPreference mUpdaterPref;
    private ChangelogPreference mChangelogPref;
    private PreferenceCategory mUpdaterPrefCategory;

    private Preference localUpdateCard;
    private Preference maintainerCard;
    private Preference donateCard;
    private Preference groupCard;

    private UpdaterController mUpdaterController;
    private UpdateInfo mUpdate;

    private String[] deviceList;
    private String[] maintainerNameList;
    private String[] maintainerLinkList;
    private String[] donateList;
    private String[] groupList;
    private int device_index = -1;

    private Thread workingThread;

    private ProgressDialog importDialog;

    private UpdateListener mListener;

    public interface UpdateListener {
        void addedUpdate();
        void importDisabled();
        void importFailed();
    }

    @Override
    public void onAttach(Activity activity) {
        mListener = (UpdateListener) activity;
        super.onAttach(activity);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        mUpdaterController = UpdaterController.getInstance(getContext());
        initDeviceConfig();
        super.onCreate(savedInstanceState);
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String key) {
        setPreferencesFromResource(R.xml.updates_prefs, key);
        mUpdaterPref = findPreference(KEY_UPDATER_PREF);
        mUpdaterPrefCategory = findPreference(KEY_UPDATER_CATEGORY);

        localUpdateCard = findPreference(KEY_LOCAL_UPDATE);
        maintainerCard = findPreference(KEY_MAINTAINER);
        donateCard = findPreference(KEY_DONATE);
        groupCard = findPreference(KEY_GROUP);

        hideUpdaterPref();
        updateCardPrefs();
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent resultData) {
        if (requestCode == SELECT_FILE && resultCode == Activity.RESULT_OK && resultData != null) {
            Uri uri = resultData.getData();
            String fileName = null;
            try (Cursor cursor = getActivity().getContentResolver().query(uri,
                    null, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIdx = cursor.getColumnIndex(DISPLAY_NAME);
                    if (nameIdx >= 0) {
                        fileName = cursor.getString(nameIdx);
                    }
                }
            }
            if (fileName == null || fileName.isEmpty()) {
                fileName = "local_update.zip";
            }
            final String resolvedFileName = fileName;
            if (importDialog != null && importDialog.isShowing()) {
                importDialog.dismiss();
            }
            importDialog = new ProgressDialog(
                    new ContextThemeWrapper(getContext(),
                            R.style.AppTheme_AlertDialogStyle));
            importDialog.setTitle(getString(R.string.local_update_title));
            importDialog.setMessage(getString(R.string.local_update_import_progress));
            importDialog.setIndeterminate(true);
            importDialog.setCancelable(false);
            importDialog.show();
            workingThread = new Thread(() -> {
                File importedFile = null;
                try {
                    importedFile = importFile(uri, resolvedFileName);
                    verifyPackage(importedFile);

                    final Runnable deleteUpdate = () -> {
                        if (mUpdaterController != null) {
                            mUpdaterController.removeUpdate(false);
                        } else {
                            Utils.cleanupDownloadsDir(getContext());
                        }
                        hideUpdaterPref();
                    };

                    final Update update = buildLocalUpdate(importedFile, resolvedFileName);
                    addUpdate(update);
                    Activity activity = getActivity();
                    if (activity == null) return;
                    activity.runOnUiThread(() -> {
                        if (importDialog != null) {
                            importDialog.dismiss();
                            importDialog = null;
                        }
                        new AlertDialog.Builder(getContext(), R.style.AppTheme_AlertDialogStyle)
                                .setTitle(R.string.local_update_title)
                                .setMessage(getString(R.string.local_update_import_success, update.getName()))
                                .setPositiveButton(R.string.local_update_import_install, (dialog, which) -> mListener.addedUpdate())
                                .setNegativeButton(android.R.string.cancel, (dialog, which) -> deleteUpdate.run())
                                .setOnCancelListener((dialog) -> deleteUpdate.run())
                                .show();
                    });
                } catch (Exception e) {
                    Log.e(TAG, "Failed to import update package", e);
                    if (importedFile != null && importedFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        importedFile.delete();
                    }

                    Activity activity = getActivity();
                    if (activity == null) return;
                    final String detail = e.getMessage();
                    activity.runOnUiThread(() -> {
                        if (importDialog != null) {
                            importDialog.dismiss();
                            importDialog = null;
                        }
                        if (detail != null && !detail.isEmpty()) {
                            Snackbar.make(activity.findViewById(R.id.main_container),
                                    detail, Snackbar.LENGTH_LONG).show();
                        } else {
                            mListener.importFailed();
                        }
                    });
                }
            }, "UpdaterLocalImport");
            workingThread.start();
        }
    }

    @Override
    public void onPause() {
        if (importDialog != null) {
            importDialog.dismiss();
            importDialog = null;
            if (workingThread != null && workingThread.isAlive()) {
                workingThread.interrupt();
                workingThread = null;
            }
        }
        super.onPause();
    }

    public void refreshUpdaterPref() {
        if (mUpdaterPref != null) {
            mUpdaterPref.notifyUpdateChanged();
        }
    }

    private void fetchChangelog(final UpdateInfo update) {
        if (!Utils.isNetworkAvailable(getContext())) {
            showSnackbar(R.string.fetch_changelog_failed, Snackbar.LENGTH_LONG);
            return;
        }

        new Thread(() -> {
            String changelog = Utils.getChangelog(getContext(), update);

            Activity activity = getActivity();
            if (activity == null) return;

            activity.runOnUiThread(() -> {
                if (changelog != null && !changelog.isEmpty()) {
                    if (mUpdaterPrefCategory != null && mChangelogPref == null) {
                        mChangelogPref = new ChangelogPreference(getContext());
                        mChangelogPref.setKey(KEY_CHANGELOG);
                        mChangelogPref.setTitle(R.string.fetch_changelog_title);
                        mUpdaterPrefCategory.addPreference(mChangelogPref);
                    }
                    if (mChangelogPref != null) {
                        mChangelogPref.setSummary(changelog);
                    }
                } else {
                    showSnackbar(R.string.fetch_changelog_failed, Snackbar.LENGTH_LONG);
                }
            });
        }, "UpdaterChangelog").start();
    }

    public void showChangelog(boolean value) {
        if (value) {
            if (mUpdaterController != null) {
                mUpdate = mUpdaterController.getCurrentUpdate();
                if (mUpdate != null) {
                    fetchChangelog(mUpdate);
                } else {
                    showSnackbar(R.string.snack_no_updates_found, Snackbar.LENGTH_SHORT);
                }
            }
        } else if (mUpdaterPrefCategory != null && mChangelogPref != null) {
            mUpdaterPrefCategory.removePreference(mChangelogPref);
            mChangelogPref = null;
        }
    }

    public void hideUpdaterPref() {
        if (mUpdaterPref != null) {
            mUpdaterPref.setVisible(false);
        }
        if (mUpdaterPrefCategory != null) {
            mUpdaterPrefCategory.setVisible(false);
        }
    }

    public void showUpdaterPref() {
        Activity activity = getActivity();
        View noNewUpdatesView = activity != null ? activity.findViewById(R.id.no_new_updates_view) : null;
        if (noNewUpdatesView != null && noNewUpdatesView.getVisibility() == View.VISIBLE) {
            hideUpdaterPref();
            return;
        }

        Update update = mUpdaterController != null ? mUpdaterController.getCurrentUpdate() : null;
        if (update != null && update.getStatus() != UpdateStatus.INSTALLATION_FAILED
                && update.getStatus() != UpdateStatus.DELETED) {
            if (mUpdaterPrefCategory != null) {
                mUpdaterPrefCategory.setVisible(true);
            }
            if (mUpdaterPref != null) {
                mUpdaterPref.setVisible(true);
            }
        } else {
            hideUpdaterPref();
        }
    }

    public void setDownloadId(@NonNull String downloadId) {
        if (mUpdaterPref != null) {
            mUpdaterPref.setDownloadId(downloadId);
        }
    }

    private Update buildLocalUpdate(File file, String fileName) {
        final Update update = new Update();
        String regex = "\\d{8}_\\d{6}";
        Matcher matcher = Pattern.compile(regex).matcher(fileName);
        long timeStamp = Instant.now().getEpochSecond();
        if (matcher.find()) {
            String timeStr = matcher.group();
            DateTimeFormatter dtf = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC);
            Instant instant = Instant.from(dtf.parse(timeStr));
            timeStamp = instant.getEpochSecond();
        }
        int sdkLevel = 0;
        String spl = null;
        try {
            OtaMetadataParser metadata = new OtaMetadataParser(file);
            if (metadata.getTimestamp() > 0) {
                timeStamp = metadata.getTimestamp();
            }
            sdkLevel = metadata.getSdkLevel();
            spl = metadata.getSecurityPatchLevel();
        } catch (IOException ignored) {
        }
        update.setName(fileName);
        update.setFile(file);
        update.setFileSize(file.length());
        update.setDownloadId(Update.LOCAL_ID);
        update.setTimestamp(timeStamp);
        update.setOsSdkLevel(sdkLevel);
        update.setOsPatchLevel(spl);
        update.setStatus(UpdateStatus.VERIFIED);
        update.setVersion(Utils.getVersion());
        return update;
    }

    private void addUpdate(Update update) {
        Utils.setPersistentStatus(getContext(), UpdateStatus.Persistent.VERIFIED);
        mUpdaterController.addUpdate(update);
    }

    @SuppressLint("SetWorldReadable")
    @SuppressWarnings("ResultOfMethodCallIgnored")
    private File importFile(Uri uri, String fileName) throws IOException {
        File downloadDir = Utils.getDownloadPath();
        if (!downloadDir.exists()) {
            downloadDir.mkdirs();
        }
        final File outFile = new File(downloadDir, fileName);
        if (outFile.exists()) {
            outFile.delete();
        }
        try (ParcelFileDescriptor parcelDescriptor = getActivity().getContentResolver()
                .openFileDescriptor(uri, "r")) {
            if (parcelDescriptor == null) {
                throw new IOException("Failed to obtain fileDescriptor");
            }
            try (FileInputStream iStream = new FileInputStream(parcelDescriptor.getFileDescriptor());
                 FileOutputStream oStream = new FileOutputStream(outFile)) {
                int read;
                final byte[] buffer = new byte[65536];
                while ((read = iStream.read(buffer)) > 0) {
                    oStream.write(buffer, 0, read);
                }
                oStream.flush();
            }
        }
        outFile.setReadable(true, false);
        return outFile;
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    private void verifyPackage(File file) throws Exception {
        PackageVerifier.Result result = PackageVerifier.verify(
                file, 0, null, null, true, Utils.getDeviceNames());
        if (!result.isVerified()) {
            if (file.exists()) {
                file.delete();
            }
            String message = result.getFailure() != null
                    ? getString(result.getFailure().getMessageRes())
                    : getString(R.string.local_update_import_failure);
            throw new Exception(message);
        }
    }

    private void initDeviceConfig() {
        if (getContext() == null) return;
        deviceList = getContext().getResources().getStringArray(R.array.config_device_list);
        maintainerNameList = getContext().getResources().getStringArray(R.array.config_maintainer_name_list);
        maintainerLinkList = getContext().getResources().getStringArray(R.array.config_maintainer_link_list);
        donateList = getContext().getResources().getStringArray(R.array.config_donate_list);
        groupList = getContext().getResources().getStringArray(R.array.config_group_list);
        device_index = getDeviceIndex();
    }

    private int getDeviceIndex() {
        final String device = Utils.getDevice();
        if (device == null || device.isEmpty() || deviceList == null) return -1;
        for (int i = 0; i < deviceList.length; ++i) {
            if (device.equals(deviceList[i])) return i;
        }
        return -1;
    }

    void updateCardPrefs() {
        if (localUpdateCard != null) {
            localUpdateCard.setOnPreferenceClickListener(pref -> {
                if (mUpdaterController.isInstallingUpdate() ||
                        mUpdaterController.isDownloading()) {
                    mListener.importDisabled();
                } else {
                    final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType(MIME_ZIP);
                    startActivityForResult(intent, SELECT_FILE);
                }
                return true;
            });
        }

        Update current = mUpdaterController != null ? mUpdaterController.getCurrentUpdate() : null;

        String maintainerName = current != null ? current.getMaintainer() : null;
        if ((maintainerName == null || maintainerName.isEmpty())
                && device_index != -1 && maintainerNameList != null
                && device_index < maintainerNameList.length) {
            maintainerName = maintainerNameList[device_index];
        }
        String maintainerLink = (device_index != -1 && maintainerLinkList != null
                && device_index < maintainerLinkList.length)
                ? maintainerLinkList[device_index] : null;
        if ((maintainerLink == null || maintainerLink.isEmpty()) && current != null) {
            maintainerLink = current.getForum();
        }

        if (maintainerCard != null) {
            if (maintainerName != null && !maintainerName.isEmpty()) {
                maintainerCard.setEnabled(true);
                maintainerCard.setSummary(maintainerName);
                final String targetMaintainerLink = maintainerLink;
                if (targetMaintainerLink != null && !targetMaintainerLink.isEmpty()) {
                    maintainerCard.setOnPreferenceClickListener(pref -> {
                        openUrl(targetMaintainerLink);
                        return true;
                    });
                } else {
                    maintainerCard.setOnPreferenceClickListener(null);
                }
            } else {
                maintainerCard.setSummary(getContext().getResources().getString(
                        R.string.maintainer_info_unknown));
                maintainerCard.setEnabled(false);
            }
        }

        String donateUrl = current != null ? current.getDonate() : null;
        if ((donateUrl == null || donateUrl.isEmpty())
                && device_index != -1 && donateList != null
                && device_index < donateList.length) {
            donateUrl = donateList[device_index];
        }
        if (donateCard != null) {
            if (donateUrl != null && !donateUrl.isEmpty()) {
                donateCard.setEnabled(true);
                final String targetDonateUrl = donateUrl;
                donateCard.setOnPreferenceClickListener(pref -> {
                    openUrl(targetDonateUrl);
                    return true;
                });
            } else {
                donateCard.setEnabled(false);
            }
        }

        String groupUrl = current != null ? current.getTelegram() : null;
        if ((groupUrl == null || groupUrl.isEmpty())
                && device_index != -1 && groupList != null
                && device_index < groupList.length) {
            groupUrl = groupList[device_index];
        }
        if (groupCard != null) {
            if (groupUrl != null && !groupUrl.isEmpty()) {
                groupCard.setEnabled(true);
                final String targetGroupUrl = groupUrl;
                groupCard.setOnPreferenceClickListener(pref -> {
                    openUrl(targetGroupUrl);
                    return true;
                });
            } else {
                groupCard.setEnabled(false);
            }
        }
    }

    private void showSnackbar(int stringId, int duration) {
        Snackbar.make(getActivity().findViewById(R.id.main_container), stringId, duration).show();
    }

    private void openUrl(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception ex) {
            showSnackbar(R.string.error_open_url, Snackbar.LENGTH_SHORT);
        }
    }
}

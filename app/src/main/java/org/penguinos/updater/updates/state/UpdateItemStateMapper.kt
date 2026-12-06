/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater.updates.state

import android.content.Context
import android.os.Build
import android.text.format.Formatter
import org.penguinos.updater.R
import org.penguinos.updater.controller.UpdaterController
import org.penguinos.updater.data.Update
import org.penguinos.updater.data.UpdateStatus
import org.penguinos.updater.deviceinfo.DeviceInfoUtils
import org.penguinos.updater.updates.action.UpdateAction
import org.penguinos.updater.updates.action.UpdateActionType
import org.penguinos.updater.updates.action.UpdateActions
import org.penguinos.updater.util.InstallUtils
import org.penguinos.updater.util.NetworkMonitor.NetworkState
import org.penguinos.updater.util.StringUtil

class UpdateItemStateMapper(
    private val context: Context,
    private val updaterController: UpdaterController,
    private val streamUpdatesEnabled: Boolean,
) {

    fun map(update: Update, networkState: NetworkState): UpdateItemState {
        val state = UpdateOperationState.from(updaterController, update)
        val canStreamUpdate = InstallUtils.canStreamUpdate(update, streamUpdatesEnabled)

        val progress = when {
            state.isDownloading -> {
                if (update.status == UpdateStatus.STARTING) {
                    ProgressState.Indeterminate
                } else {
                    ProgressState.Determinate(
                        percent = update.progress.toFloat(),
                        downloadedSize = downloadedSize(update),
                        eta = update.eta.takeIf { it > 0 }
                            ?.let { StringUtil.formatETA(context, it * 1000).toString() }
                            ?: "",
                    )
                }
            }

            state.isDownloadPaused -> ProgressState.Determinate(
                percent = update.progress.toFloat(),
                downloadedSize = downloadedSize(update),
                eta = "",
            )

            state.isVerifying || state.isFinalizing -> ProgressState.Indeterminate

            state.isInstalling -> ProgressState.Determinate(
                percent = update.installProgress.toFloat(),
                downloadedSize = "",
                eta = "",
            )

            else -> null
        }

        val buttonActions = when (state.phase) {
            UpdateOperationPhase.DOWNLOADING -> ActionButtons(
                primary = action(UpdateActionType.PAUSE_DOWNLOAD),
                secondary = action(UpdateActionType.CANCEL_DOWNLOAD),
            )

            UpdateOperationPhase.DOWNLOAD_PAUSED,
            UpdateOperationPhase.DOWNLOAD_ERROR -> ActionButtons(
                primary = action(
                    type = UpdateActionType.RESUME_DOWNLOAD,
                    enabled = networkState.isOnline,
                ),
                secondary = action(UpdateActionType.CANCEL_DOWNLOAD),
            )

            UpdateOperationPhase.VERIFYING -> ActionButtons(
                primary = action(
                    type = UpdateActionType.START_INSTALL,
                    enabled = false,
                ),
            )

            UpdateOperationPhase.VERIFIED -> ActionButtons(
                primary = when {
                    state.requiresManualInstall -> action(
                        type = UpdateActionType.OPEN_GUIDE,
                    )

                    state.canInstall -> action(
                        type = UpdateActionType.START_INSTALL,
                        enabled = !state.isBusy,
                    )

                    state.canDelete -> action(
                        type = UpdateActionType.DELETE,
                        enabled = !state.isBusy,
                    )

                    else -> action(
                        type = UpdateActionType.SHOW_INFO,
                        enabled = !state.isBusy,
                    )
                },
            )

            UpdateOperationPhase.INSTALLATION_FAILED -> ActionButtons(
                primary = when {
                    state.requiresManualInstall -> action(
                        type = UpdateActionType.OPEN_GUIDE,
                    )

                    !state.canInstall -> action(
                        type = UpdateActionType.SHOW_INFO,
                        enabled = !state.isBusy,
                    )

                    // Try again with the package that is already here
                    update.hasVerifiedPackage() && update.hasFullyDownloadedPackage() -> action(
                        type = UpdateActionType.START_INSTALL,
                        enabled = !state.isBusy,
                    )

                    else -> action(
                        type = UpdateActionType.START_DOWNLOAD,
                        enabled = networkState.isOnline && update.downloadUrl != null,
                    )
                },
            )

            UpdateOperationPhase.INSTALLING_RECOVERY -> ActionButtons(
                primary = action(UpdateActionType.CANCEL_INSTALL),
            )

            UpdateOperationPhase.INSTALLING,
            UpdateOperationPhase.FINALIZING -> ActionButtons(
                primary = action(UpdateActionType.PAUSE_INSTALL),
                secondary = action(UpdateActionType.CANCEL_INSTALL),
            )

            UpdateOperationPhase.INSTALLATION_SUSPENDED -> ActionButtons(
                primary = action(UpdateActionType.RESUME_INSTALL),
                secondary = action(UpdateActionType.CANCEL_INSTALL),
            )

            UpdateOperationPhase.WAITING_FOR_REBOOT -> ActionButtons(
                primary = action(UpdateActionType.REBOOT),
            )

            else -> ActionButtons(
                primary = when {
                    state.requiresManualInstall -> action(
                        type = UpdateActionType.OPEN_GUIDE,
                    )

                    !state.canInstall -> action(
                        type = UpdateActionType.SHOW_INFO,
                        enabled = !state.isBusy,
                    )

                    canStreamUpdate -> action(
                        type = UpdateActionType.START_INSTALL,
                        enabled = networkState.isOnline && !state.isBusy,
                    )

                    else -> action(
                        type = UpdateActionType.START_DOWNLOAD,
                        enabled = networkState.isOnline && update.downloadUrl != null,
                    )
                },
            )
        }
        val actions = UpdateActions(
            primary = buttonActions.primary,
            secondary = buttonActions.secondary,
            overflow = buildList {
                if (state.canExport) {
                    add(action(UpdateActionType.EXPORT, enabled = !state.isBusy))
                }
                if (state.canDelete) {
                    add(action(type = UpdateActionType.DELETE, enabled = !state.isBusy))
                }
                if (update.downloadUrl != null) {
                    add(action(UpdateActionType.VIEW_DOWNLOADS))
                }
            },
        )

        return UpdateItemState(
            downloadId = update.downloadId,
            isLocal = state.isFullyDownloaded,
            buildDate = StringUtil.formatBuildDate(context, update.timestamp),
            buildVersion = context.getString(
                R.string.list_build_version,
                update.version,
            ),
            version = update.version,
            status = statusText(state, update),
            fileSize = Formatter.formatShortFileSize(context, update.fileSize),
            isIncremental = update.isIncremental,
            androidUpdateInfo = when {
                update.osSdkLevel > DeviceInfoUtils.sdkLevel ->
                    context.getString(R.string.list_major_android_upgrade)
                update.osSdkLevel == DeviceInfoUtils.sdkLevel ->
                    context.getString(
                        R.string.header_android_version,
                        Build.VERSION.RELEASE_OR_PREVIEW_DISPLAY,
                    )
                else -> ""
            },
            securityUpdate = update.osPatchLevel?.let {
                StringUtil.formatSecurityPatch(context, it)
            } ?: "",
            installNote = when (state.installBlockedReason) {
                InstallUtils.BlockedReason.DOWNGRADE -> R.string.list_downgrade_blocked
                InstallUtils.BlockedReason.VERSION_UNSUPPORTED -> R.string.list_major_upgrade_recovery_install
                InstallUtils.BlockedReason.NONE -> R.string.list_full_install
            },
            progress = progress,
            actions = actions,
        )
    }

    private fun statusText(state: UpdateOperationState, update: Update): String {
        val installFailure = update.installFailure
        val verificationFailure = update.verificationFailure
        return when {
            state.phase == UpdateOperationPhase.INSTALLATION_FAILED && installFailure != null ->
                context.getString(
                    R.string.install_failed_reason,
                    context.getString(installFailure.messageRes),
                )

            verificationFailure == null -> state.titleRes?.let { context.getString(it) } ?: ""

            verificationFailure.isVerification -> context.getString(
                R.string.verification_failed_reason,
                context.getString(verificationFailure.messageRes),
            )

            else -> context.getString(verificationFailure.messageRes)
        }
    }

    private fun downloadedSize(update: Update): String {
        // Parallel downloads fill the package out of order, so its file size says nothing
        val downloaded = Formatter.formatShortFileSize(
            context,
            update.fileSize * update.progress / 100,
        )
        val total = Formatter.formatShortFileSize(context, update.fileSize)

        return context.getString(R.string.list_download_progress_newer, downloaded, total)
    }

    private data class ActionButtons(
        val primary: UpdateAction,
        val secondary: UpdateAction? = null,
    )

    private fun action(
        type: UpdateActionType,
        enabled: Boolean = true,
    ) = UpdateAction(
        type = type,
        enabled = enabled,
    )
}

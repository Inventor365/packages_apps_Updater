/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.penguinos.updater

import android.content.ActivityNotFoundException
import android.content.Intent
import android.icu.text.NumberFormat
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.android.settingslib.spa.framework.compose.LocalNavController
import com.android.settingslib.spa.framework.compose.NavControllerWrapper
import com.android.settingslib.spa.framework.theme.SettingsTheme
import com.android.settingslib.spa.widget.scaffold.MoreOptionsAction
import org.penguinos.updater.controller.UpdaterController
import org.penguinos.updater.data.Update
import org.penguinos.updater.data.UpdateStatus
import org.penguinos.updater.deviceinfo.DeviceInfoUtils
import org.penguinos.updater.preferences.PreferencesActivity
import org.penguinos.updater.ui.GlassCircle
import org.penguinos.updater.ui.PillProgress
import org.penguinos.updater.ui.ProgressPill
import org.penguinos.updater.ui.SoftwareVersionCard
import org.penguinos.updater.ui.UpdateHero
import org.penguinos.updater.ui.WhatsNew
import org.penguinos.updater.ui.pageContentColor
import org.penguinos.updater.ui.rememberWhatsNew
import org.penguinos.updater.ui.softwareUpdateBackground
import org.penguinos.updater.updates.UpdateList
import org.penguinos.updater.updates.action.AlertDialogState
import org.penguinos.updater.updates.action.UpdateAction
import org.penguinos.updater.updates.action.UpdateActionDialog
import org.penguinos.updater.updates.action.UpdateActionHandler
import org.penguinos.updater.updates.action.UpdateActionType
import org.penguinos.updater.updates.state.ProgressState
import org.penguinos.updater.updates.state.UpdateItemState
import org.penguinos.updater.updates.state.UpdateItemStateMapper
import org.penguinos.updater.updatescheck.UpdatesCheckModel
import org.penguinos.updater.updatescheck.UpdatesCheckState
import org.penguinos.updater.updatescheck.UpdatesCheckUiState
import org.penguinos.updater.updatescheck.formatLastCheckedText
import org.penguinos.updater.updatescheck.rememberUpdatesCheckUiState
import org.penguinos.updater.util.StringUtil

private val AuroraAccent = Color(0xFFC8783E)

abstract class UpdatesScaffoldActivity : ComponentActivity() {
    private val viewModel by viewModels<UpdatesViewModel>()
    private var activeUpdaterController: UpdaterController? by mutableStateOf(null)
    private var controllerStateVersion: Int by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
    }

    protected fun setupCompose() {
        setContent {
            val navController = remember {
                object : NavControllerWrapper {
                    override fun navigate(route: String, popUpCurrent: Boolean) {}
                    override fun navigateBack() = finish()
                }
            }

            CompositionLocalProvider(LocalNavController provides navController) {
                SettingsTheme {
                    val auroraScheme = MaterialTheme.colorScheme.copy(
                        primary = AuroraAccent,
                        onPrimary = Color.White,
                        secondary = AuroraAccent,
                        onSecondary = Color.White,
                        tertiary = AuroraAccent,
                        onTertiary = Color.White,
                    )
                    MaterialTheme(colorScheme = auroraScheme) {
                    val uiState by viewModel.uiState.collectAsState()
                    UpdatesScaffoldContent(
                        uiState = uiState,
                        updaterController = activeUpdaterController,
                        controllerStateVersion = controllerStateVersion,
                        onRefreshClick = { onRefreshClick() },
                        onLocalUpdateClick = { onLocalUpdateClick() },
                        onPreferencesClick = {
                            startActivity(
                                Intent(
                                    this@UpdatesScaffoldActivity,
                                    PreferencesActivity::class.java,
                                )
                            )
                        },
                        onControllerStateChanged = { notifyControllerStateChanged() },
                    )
                    }
                }
            }
        }
    }

    protected fun setUpdaterController(controller: UpdaterController?) {
        activeUpdaterController = controller
        notifyControllerStateChanged()
    }

    protected fun notifyControllerStateChanged() {
        controllerStateVersion++
    }

    open fun onRefreshClick() {}
    open fun onLocalUpdateClick() {}
    open fun exportUpdate(update: Update) {}
}

@Composable
private fun UpdatesScaffoldContent(
    uiState: UpdatesViewModel.UiState,
    updaterController: UpdaterController?,
    controllerStateVersion: Int,
    onRefreshClick: () -> Unit,
    onLocalUpdateClick: () -> Unit,
    onPreferencesClick: () -> Unit,
    onControllerStateChanged: () -> Unit,
) {
    val title = getTitleForUpdateStatus(uiState.updates)

    val actionDialogState = remember { mutableStateOf<AlertDialogState?>(null) }
    actionDialogState.value?.let { dialog ->
        UpdateActionDialog(
            dialog = dialog,
            onDismiss = { actionDialogState.value = null },
        )
    }

    val context = LocalContext.current
    val activity = context as UpdatesScaffoldActivity

    LaunchedEffect(title) { activity.title = title }

    val items = rememberUpdateItems(uiState.updates, updaterController, controllerStateVersion)
    val actionHandler = remember(updaterController) {
        updaterController?.let { controller ->
            UpdateActionHandler(
                activity = activity,
                updaterController = controller,
                exportUpdate = { update -> activity.exportUpdate(update) },
                showDialog = { actionDialogState.value = it },
            )
        }
    }
    val onAction: (UpdateAction, String) -> Unit = { action, downloadId ->
        updaterController?.getUpdate(downloadId)?.let { update ->
            actionHandler?.perform(action, update)
            onControllerStateChanged()
        }
    }
    val checkModel = uiState.updatesCheckModel
    val checkUiState = rememberUpdatesCheckUiState(checkModel.state)
    // The build being worked on leads; otherwise the newest one.
    val lead = items.firstOrNull { it.progress != null } ?: items.firstOrNull()
    val others = items.filter { it.downloadId != lead?.downloadId }
    val whatsNew = rememberWhatsNew(context, DeviceInfoUtils.device)

    val page: @Composable (Modifier) -> Unit = { modifier ->
        PageContent(
            lead = lead,
            others = others,
            whatsNew = whatsNew,
            checkModel = checkModel,
            checkUiState = checkUiState,
            onAction = onAction,
            modifier = modifier,
        )
    }
    val pill: @Composable () -> Unit = {
        BottomPill(
            lead = lead,
            checkModel = checkModel,
            checkUiState = checkUiState,
            onAction = onAction,
            onRefreshClick = onRefreshClick,
        )
    }
    // A local package has no version of its own; the hero then shows the running one.
    val heroVersion =
        lead?.version?.takeIf { it.firstOrNull()?.isDigit() == true } ?: DeviceInfoUtils.buildVersion

    Box(modifier = Modifier.fillMaxSize().softwareUpdateBackground()) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            PageTopBar(
                title = stringResource(R.string.software_update_title),
                onBack = { activity.finish() },
                showCheckForUpdates = lead != null && checkModel.canCheckForUpdates,
                onRefreshClick = onRefreshClick,
                onLocalUpdateClick = onLocalUpdateClick,
                onPreferencesClick = onPreferencesClick,
            )
            if (isWideScreen()) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Box(
                        Modifier.weight(1f).fillMaxHeight(),
                        contentAlignment = Alignment.Center,
                    ) {
                        UpdateHero(heroVersion, numberSize = 96.sp)
                    }
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(end = 16.dp)
                    ) {
                        page(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                        )
                        pill()
                    }
                }
            } else {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    UpdateHero(
                        heroVersion,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp, bottom = 32.dp),
                    )
                    page(Modifier.fillMaxWidth())
                }
                pill()
            }
        }
    }
}

@Composable
private fun PageTopBar(
    title: String,
    onBack: () -> Unit,
    showCheckForUpdates: Boolean,
    onRefreshClick: () -> Unit,
    onLocalUpdateClick: () -> Unit,
    onPreferencesClick: () -> Unit,
) {
    val content = pageContentColor()
    CompositionLocalProvider(LocalContentColor provides content) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassCircle {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.navigate_up),
                    )
                }
            }
            Text(
                text = title,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                color = content,
                fontSize = 22.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            GlassCircle {
                UpdaterOverflowMenu(
                    showCheckForUpdates = showCheckForUpdates,
                    onRefreshClick = onRefreshClick,
                    onLocalUpdateClick = onLocalUpdateClick,
                    onPreferencesClick = onPreferencesClick,
                )
            }
        }
    }
}

@Composable
private fun PageContent(
    lead: UpdateItemState?,
    others: List<UpdateItemState>,
    whatsNew: WhatsNew?,
    checkModel: UpdatesCheckModel,
    checkUiState: UpdatesCheckUiState,
    onAction: (UpdateAction, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val content = pageContentColor()
    val checkStatus = when (checkUiState.displayedState) {
        UpdatesCheckState.Idle -> null
        UpdatesCheckState.Checking -> stringResource(R.string.checking_for_updates)
        UpdatesCheckState.NoInternet -> stringResource(R.string.check_your_internet_connection)
        UpdatesCheckState.Error -> stringResource(R.string.updates_check_failed)
    }
    Column(
        modifier = modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (lead != null) {
            val progress = lead.progress as? ProgressState.Determinate
            val installing = lead.actions.primary.type in InstallActions
            SoftwareVersionCard(
                versionLine = listOf(
                    "${lead.buildVersion} · ${lead.buildDate}",
                    if (lead.isIncremental) {
                        stringResource(R.string.software_size_incremental, lead.fileSize)
                    } else {
                        lead.fileSize
                    },
                ).joinToString("  |  "),
                details = listOfNotNull(
                    lead.status.takeIf { it.isNotEmpty() },
                    progress?.let {
                        listOf(it.downloadedSize, it.eta).filter { s -> s.isNotEmpty() }
                            .joinToString(" · ").takeIf { s -> s.isNotEmpty() }
                    },
                    // Only a major Android upgrade is worth a line; the version is PenguinOS's.
                    lead.androidUpdateInfo.takeIf {
                        it == stringResource(R.string.list_major_android_upgrade)
                    },
                    lead.securityUpdate.takeIf { it.isNotEmpty() }
                        ?.let { stringResource(R.string.list_security_update, it) },
                ),
                note = when {
                    installing -> stringResource(R.string.install_screen_warning)
                    lead.installNote == R.string.list_full_install -> null
                    lead.installNote == R.string.list_major_upgrade_recovery_install ->
                        stringResource(lead.installNote, stringResource(R.string.brand_name))
                    else -> stringResource(lead.installNote)
                },
                aboutTitle = stringResource(R.string.about_this_update),
                whatsNew = whatsNew,
                actions = (listOfNotNull(lead.actions.secondary) + lead.actions.overflow)
                    .filter { it.enabled && it.type != lead.actions.primary.type }
                    .map { action ->
                        action.type.title(context) to { onAction(action, lead.downloadId) }
                    },
            )
        } else {
            val buildDate = remember {
                StringUtil.formatBuildDate(context, DeviceInfoUtils.buildDateTimestamp)
            }
            SoftwareVersionCard(
                versionLine = stringResource(
                    R.string.header_build_version,
                    DeviceInfoUtils.buildVersion,
                ) + " · " + buildDate,
                details = listOf(
                    stringResource(
                        R.string.list_security_update,
                        StringUtil.formatSecurityPatch(context, DeviceInfoUtils.buildSecurityPatch),
                    ),
                ),
                note = checkStatus ?: stringResource(R.string.software_up_to_date),
                aboutTitle = stringResource(R.string.about_this_version),
                whatsNew = whatsNew,
                actions = emptyList(),
            )
        }

        if (others.isNotEmpty()) {
            Text(
                text = stringResource(R.string.other_builds),
                modifier = Modifier.padding(start = 8.dp),
                color = content,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            UpdateList(
                items = others,
                isUpdatesCheckStatusVisible = true,
                onAction = onAction,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val lastChecked = remember(checkModel.lastCheckedTimestamp) {
            formatLastCheckedText(context, checkModel.lastCheckedTimestamp)
        }
        Text(
            text = if (lead != null && checkStatus != null) checkStatus else lastChecked,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            color = content.copy(alpha = 0.7f),
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
        )
    }
}

private val InstallActions = setOf(
    UpdateActionType.PAUSE_INSTALL,
    UpdateActionType.RESUME_INSTALL,
    UpdateActionType.CANCEL_INSTALL,
)

@Composable
private fun BottomPill(
    lead: UpdateItemState?,
    checkModel: UpdatesCheckModel,
    checkUiState: UpdatesCheckUiState,
    onAction: (UpdateAction, String) -> Unit,
    onRefreshClick: () -> Unit,
) {
    val context = LocalContext.current
    val modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
    if (lead == null) {
        val checking = checkUiState.displayedState == UpdatesCheckState.Checking
        if (!checkModel.canCheckForUpdates && !checking) return
        ProgressPill(
            label = stringResource(
                if (checking) R.string.checking_for_updates else R.string.check_for_updates
            ),
            progress = if (checking) PillProgress.Indeterminate else PillProgress.None,
            enabled = !checking,
            onClick = onRefreshClick,
            modifier = modifier,
        )
        return
    }
    val primary = lead.actions.primary
    val percent = (lead.progress as? ProgressState.Determinate)?.percent
    val percentText = percent?.let { NumberFormat.getPercentInstance().format(it / 100f) } ?: ""
    val label = when (primary.type) {
        UpdateActionType.PAUSE_DOWNLOAD ->
            if (percent == null) stringResource(R.string.download_starting_notification)
            else stringResource(R.string.pill_downloading, percentText)
        UpdateActionType.RESUME_DOWNLOAD,
        UpdateActionType.RESUME_INSTALL ->
            if (percent == null) primary.type.title(context)
            else stringResource(R.string.pill_resume, percentText)
        UpdateActionType.PAUSE_INSTALL ->
            if (percent == null) stringResource(R.string.finalizing_package)
            else stringResource(R.string.pill_installing, percentText)
        UpdateActionType.START_INSTALL ->
            when {
                lead.progress != null -> stringResource(R.string.list_verifying_update)
                lead.isLocal -> primary.type.title(context)
                else -> stringResource(R.string.action_download_install)
            }
        else -> primary.type.title(context)
    }
    ProgressPill(
        label = label,
        progress = when (val p = lead.progress) {
            is ProgressState.Determinate -> PillProgress.Determinate(p.percent / 100f)
            ProgressState.Indeterminate -> PillProgress.Indeterminate
            null -> PillProgress.None
        },
        enabled = primary.enabled,
        onClick = { onAction(primary, lead.downloadId) },
        modifier = modifier,
    )
}

@Composable
private fun rememberUpdateItems(
    updates: List<Update>,
    updaterController: UpdaterController?,
    controllerStateVersion: Int,
): List<UpdateItemState> {
    val context = LocalContext.current
    val networkMonitor =
        remember { (context.applicationContext as UpdaterApplication).networkMonitor }
    val networkState by networkMonitor.networkState.collectAsState(
        initial = networkMonitor.currentNetworkState,
    )
    val userPreferencesRepository =
        remember { (context.applicationContext as UpdaterApplication).userPreferencesRepository }
    val streamUpdatesEnabled by userPreferencesRepository.streamUpdatesFlow.collectAsState(
        initial = true,
    )

    return remember(
        updates,
        updaterController,
        networkState,
        streamUpdatesEnabled,
        controllerStateVersion,
    ) {
        val controller = updaterController ?: return@remember emptyList()
        val mapper = UpdateItemStateMapper(context, controller, streamUpdatesEnabled)
        updates.mapNotNull { update ->
            controller.getUpdate(update.downloadId)?.let {
                mapper.map(it, networkState)
            }
        }
    }
}

@Composable
private fun UpdaterOverflowMenu(
    showCheckForUpdates: Boolean,
    onRefreshClick: () -> Unit,
    onLocalUpdateClick: () -> Unit,
    onPreferencesClick: () -> Unit,
) {
    val context = LocalContext.current
    MoreOptionsAction {
        if (showCheckForUpdates) {
            MenuItem(text = stringResource(R.string.check_for_updates)) { onRefreshClick() }
        }
        MenuItem(text = stringResource(R.string.show_changelog)) {
            val url = context.getString(R.string.menu_changelog_url, DeviceInfoUtils.device)
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
            } catch (_: ActivityNotFoundException) {
            }
        }
        MenuItem(text = stringResource(R.string.report_issues)) {
            val url = context.getString(R.string.report_issue_url)
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
            } catch (_: ActivityNotFoundException) {
            }
        }
        MenuItem(text = stringResource(R.string.local_update_import)) { onLocalUpdateClick() }
        MenuItem(text = stringResource(R.string.menu_preferences)) { onPreferencesClick() }
    }
}

@Composable
private fun isWideScreen(): Boolean {
    val minWideScreenWidth = 600.dp
    val density = LocalDensity.current
    val windowSize = LocalWindowInfo.current.containerSize

    return with(density) { windowSize.width.toDp() >= minWideScreenWidth }
}

@Composable
private fun getTitleForUpdateStatus(updates: List<Update>): String = when {
    updates.any { it.status == UpdateStatus.UPDATED_NEED_REBOOT } ->
        stringResource(R.string.installing_update_finished)

    updates.any { it.status == UpdateStatus.INSTALLATION_FAILED } ->
        stringResource(R.string.installing_update_error)

    updates.any {
        it.status == UpdateStatus.INSTALLING ||
                it.status == UpdateStatus.INSTALLATION_SUSPENDED
    } -> stringResource(R.string.installing_update)

    else -> stringResource(R.string.display_name)
}

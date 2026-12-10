package id.homebase.core.ui.screens.devmenu

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.PhotoCamera
import id.homebase.resources.call_lab_title
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat_kmp.homebase_common.BuildConfig
import id.homebase.api.client.diagnostics.LastKnownServerIp
import id.homebase.api.client.diagnostics.NetworkDiagnostics
import id.homebase.api.client.diagnostics.ProbeStage
import id.homebase.api.client.diagnostics.ProbeStatus
import id.homebase.api.client.diagnostics.ResolutionRung
import id.homebase.api.client.diagnostics.ResolutionSource
import id.homebase.core.camera.CameraModes
import id.homebase.core.camera.rememberInAppCameraManager
import id.homebase.core.clipboard.rememberCopyToClipboard
import id.homebase.api.file.contentType
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.name
import io.github.vinceglb.filekit.size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.core.widget.SettingsSectionHeader
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.dev_menu_camera_cancelled
import id.homebase.resources.dev_menu_camera_result_name
import id.homebase.resources.dev_menu_camera_result_size
import id.homebase.resources.dev_menu_camera_result_title
import id.homebase.resources.dev_menu_camera_result_type
import id.homebase.resources.dev_menu_clear_data
import id.homebase.resources.dev_menu_open_camera
import id.homebase.resources.dev_menu_open_camera_desc
import id.homebase.resources.ok
import id.homebase.resources.dev_menu_force_logout
import id.homebase.resources.dev_menu_force_logout_confirm_action
import id.homebase.resources.dev_menu_force_logout_confirm_message
import id.homebase.resources.dev_menu_force_logout_confirm_title
import id.homebase.resources.dev_menu_crash_confirm_action
import id.homebase.resources.dev_menu_crash_confirm_message
import id.homebase.resources.dev_menu_crash_confirm_title
import id.homebase.resources.dev_menu_force_sync
import id.homebase.core.location.tracking.appBackgroundIsReported
import id.homebase.resources.dev_menu_frame_hitch_logging
import id.homebase.resources.dev_menu_moments_in_chat
import id.homebase.resources.dev_menu_moments_in_chat_desc
import id.homebase.resources.dev_menu_frame_hitch_logging_desc
import id.homebase.resources.dev_menu_profile_card
import id.homebase.resources.dev_menu_profile_card_desc
import id.homebase.resources.dev_menu_network_captive_portal
import id.homebase.resources.dev_menu_network_copy
import id.homebase.resources.dev_menu_network_last_good_ip
import id.homebase.resources.dev_menu_network_last_good_ip_none
import id.homebase.resources.dev_menu_network_rung_doh
import id.homebase.resources.dev_menu_network_rung_last_ip
import id.homebase.resources.dev_menu_network_rung_system_dns
import id.homebase.resources.dev_menu_run_network_diagnostics
import id.homebase.resources.dev_menu_section_crashlytics
import id.homebase.resources.dev_menu_section_network
import id.homebase.resources.dev_menu_section_database
import id.homebase.resources.dev_menu_section_misc
import id.homebase.resources.dev_menu_section_sync
import id.homebase.resources.dev_menu_section_testing
import id.homebase.resources.dev_menu_test_notification
import id.homebase.resources.dev_menu_test_scheduled_push
import id.homebase.resources.dev_menu_test_temporal_read
import id.homebase.resources.dev_menu_title
import id.homebase.resources.dev_menu_trigger_test_crash
import id.homebase.resources.dev_menu_trigger_test_crash_description
import id.homebase.resources.menu_back
import kotlinx.coroutines.launch
import kotlin.time.Clock
import org.jetbrains.compose.resources.stringResource

@Composable
fun DeveloperMenuScreen(
    viewModel: DeveloperMenuViewModel,
    onBackClick: () -> Unit,
    onNavigateToScheduledPushTest: () -> Unit,
    onNavigateToCallLab: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(uiState.uiEvent) {
        when (val event = uiState.uiEvent) {
            null -> {}
            is DeveloperMenuUiEvent.Back -> {
                viewModel.eventConsumed()
                onBackClick()
            }

            is DeveloperMenuUiEvent.Error -> {
                viewModel.eventConsumed()
                scope.launch { snackbarHostState.showSnackbar(message = event.errorMessage) }
            }

            is DeveloperMenuUiEvent.Success -> {
                viewModel.eventConsumed()
                scope.launch { snackbarHostState.showSnackbar(message = event.message) }
            }
        }
    }

    DeveloperMenuUi(
        snackbarHostState = snackbarHostState,
        uiState = uiState,
        onAction = viewModel::onUiAction,
        onBackClick = onBackClick,
        onNavigateToScheduledPushTest = onNavigateToScheduledPushTest,
        onNavigateToCallLab = onNavigateToCallLab,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperMenuUi(
    snackbarHostState: SnackbarHostState,
    uiState: DeveloperMenuUiState,
    onAction: (DeveloperMenuUiAction) -> Unit,
    onBackClick: () -> Unit,
    onNavigateToScheduledPushTest: () -> Unit,
    onNavigateToCallLab: () -> Unit = {},
) {
    val scrollState = rememberScrollState()
    var showCrashConfirm by remember { mutableStateOf(false) }
    var showForceLogoutConfirm by remember { mutableStateOf(false) }
    val copyToClipboard = rememberCopyToClipboard(snackbarHostState)
    val scope = rememberCoroutineScope()
    var cameraResult by remember { mutableStateOf<CameraCaptureResult?>(null) }
    val camera = rememberInAppCameraManager(allowedModes = CameraModes.PhotoAndVideo) { file ->
        scope.launch { cameraResult = CameraCaptureResult.of(file) }
    }

    cameraResult?.let { result ->
        AlertDialog(
            onDismissRequest = { cameraResult = null },
            title = { Text(stringResource(MR.string.dev_menu_camera_result_title)) },
            text = {
                Text(
                    if (result.name == null) {
                        stringResource(MR.string.dev_menu_camera_cancelled)
                    } else {
                        listOf(
                            stringResource(MR.string.dev_menu_camera_result_name, result.name),
                            stringResource(MR.string.dev_menu_camera_result_size, result.sizeBytes.toString()),
                            stringResource(MR.string.dev_menu_camera_result_type, result.contentType.orEmpty()),
                        ).joinToString("\n")
                    },
                    modifier = Modifier.testTag("cameraResultText"),
                )
            },
            confirmButton = {
                TextButton(onClick = { cameraResult = null }) { Text(stringResource(MR.string.ok)) }
            },
        )
    }

    if (showCrashConfirm) {
        AlertDialog(
            onDismissRequest = { showCrashConfirm = false },
            title = { Text(stringResource(MR.string.dev_menu_crash_confirm_title)) },
            text = { Text(stringResource(MR.string.dev_menu_crash_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCrashConfirm = false
                        onAction(DeveloperMenuUiAction.TriggerTestCrash)
                    },
                ) {
                    Text(
                        text = stringResource(MR.string.dev_menu_crash_confirm_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showCrashConfirm = false }) {
                    Text(stringResource(MR.string.cancel))
                }
            },
        )
    }

    if (showForceLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showForceLogoutConfirm = false },
            title = { Text(stringResource(MR.string.dev_menu_force_logout_confirm_title)) },
            text = { Text(stringResource(MR.string.dev_menu_force_logout_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForceLogoutConfirm = false
                        onAction(DeveloperMenuUiAction.ForceLogout)
                    },
                ) {
                    Text(
                        text = stringResource(MR.string.dev_menu_force_logout_confirm_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showForceLogoutConfirm = false }) {
                    Text(stringResource(MR.string.cancel))
                }
            },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(MR.string.dev_menu_title)) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(MR.string.menu_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(scrollState),
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            DevSectionHeader(title = stringResource(MR.string.dev_menu_section_misc))
            DevFootnote(text = BuildConfig.APP_BUILD_TIME)

            DevSectionHeader(title = stringResource(MR.string.dev_menu_section_sync))
            SettingsRow(
                icon = Icons.Outlined.ContactPage,
                title = stringResource(MR.string.dev_menu_profile_card),
                supportingText = stringResource(MR.string.dev_menu_profile_card_desc),
                action = SettingsRowAction.Toggle(
                    checked = uiState.profileCardEnabled,
                    onCheckedChange = {
                        onAction(DeveloperMenuUiAction.SetProfileCardEnabled(it))
                    },
                ),
            )
            SettingsRow(
                icon = Icons.Outlined.AutoAwesome,
                title = stringResource(MR.string.dev_menu_moments_in_chat),
                supportingText = stringResource(MR.string.dev_menu_moments_in_chat_desc),
                action = SettingsRowAction.Toggle(
                    checked = uiState.momentsInChatEnabled,
                    onCheckedChange = {
                        onAction(DeveloperMenuUiAction.SetMomentsInChatEnabled(it))
                    },
                ),
            )
            // Off where hiding the app isn't reported (desktop, web), so the switch would do nothing there.
            if (appBackgroundIsReported) SettingsRow(
                icon = Icons.Outlined.Speed,
                title = stringResource(MR.string.dev_menu_frame_hitch_logging),
                supportingText = stringResource(MR.string.dev_menu_frame_hitch_logging_desc),
                action = SettingsRowAction.Toggle(
                    checked = uiState.frameHitchLoggingEnabled,
                    onCheckedChange = {
                        onAction(DeveloperMenuUiAction.SetFrameHitchLoggingEnabled(it))
                    },
                ),
            )

            SettingsRow(
                icon = Icons.Outlined.Sync,
                title = stringResource(MR.string.dev_menu_force_sync),
                action = SettingsRowAction.Invoke {
                    onAction(DeveloperMenuUiAction.ForceSyncAll)
                },
            )

            // Layered DNS/TCP/TLS/ping probe (issue #1078)
            NetworkStatusSection(
                isRunning = uiState.isRunningNetworkDiagnostic,
                lastKnownGoodIp = uiState.lastKnownGoodIp,
                diagnostics = uiState.networkDiagnostics,
                onRun = { onAction(DeveloperMenuUiAction.RunNetworkDiagnostics) },
                onCopy = copyToClipboard,
            )

            DevSectionHeader(title = stringResource(MR.string.dev_menu_section_database))
            SettingsRow(
                icon = Icons.Outlined.DeleteSweep,
                title = stringResource(MR.string.dev_menu_clear_data),
                isDestructive = true,
                action = SettingsRowAction.Invoke {
                    onAction(DeveloperMenuUiAction.ClearAllData)
                },
            )
            SettingsRow(
                icon = Icons.AutoMirrored.Outlined.Logout,
                title = stringResource(MR.string.dev_menu_force_logout),
                isDestructive = true,
                action = SettingsRowAction.Invoke { showForceLogoutConfirm = true },
            )

            DevSectionHeader(title = stringResource(MR.string.dev_menu_section_testing))
            SettingsRow(
                icon = Icons.Outlined.NotificationsActive,
                title = stringResource(MR.string.dev_menu_test_notification),
                action = SettingsRowAction.Invoke {
                    onAction(DeveloperMenuUiAction.TestRichNotification)
                },
            )
            SettingsRow(
                icon = Icons.Outlined.LocationOn,
                title = stringResource(MR.string.dev_menu_test_temporal_read),
                action = SettingsRowAction.Invoke {
                    onAction(DeveloperMenuUiAction.TestTemporalLocationRead)
                },
            )
            SettingsRow(
                modifier = Modifier.testTag("openCameraRow"),
                icon = Icons.Outlined.PhotoCamera,
                title = stringResource(MR.string.dev_menu_open_camera),
                supportingText = stringResource(MR.string.dev_menu_open_camera_desc),
                action = SettingsRowAction.Invoke { camera.launch() },
            )
            SettingsRow(
                modifier = Modifier.testTag("scheduledPushTestRow"),
                icon = Icons.Outlined.Schedule,
                title = stringResource(MR.string.dev_menu_test_scheduled_push),
                action = SettingsRowAction.Navigate(onNavigateToScheduledPushTest),
            )
            SettingsRow(
                modifier = Modifier.testTag("callLabRow"),
                icon = Icons.Outlined.Call,
                title = stringResource(MR.string.call_lab_title),
                action = SettingsRowAction.Navigate(onNavigateToCallLab),
            )

            DevSectionHeader(title = stringResource(MR.string.dev_menu_section_crashlytics))
            SettingsRow(
                icon = Icons.Outlined.Warning,
                title = stringResource(MR.string.dev_menu_trigger_test_crash),
                isDestructive = true,
                action = SettingsRowAction.Invoke { showCrashConfirm = true },
            )
            DevFootnote(text = stringResource(MR.string.dev_menu_trigger_test_crash_description))

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

/**
 * Layered network probe result panel (issue #1078): a Run button, a spinner while probing, one row
 * per DNS/TCP/TLS/ping stage colored by outcome, a captive-portal warning, and a copy-to-clipboard
 * button so the whole snapshot can be pasted into an issue.
 */
@Composable
private fun NetworkStatusSection(
    isRunning: Boolean,
    lastKnownGoodIp: LastKnownServerIp?,
    diagnostics: NetworkDiagnostics?,
    onRun: () -> Unit,
    onCopy: (String) -> Unit,
) {
    DevSectionHeader(title = stringResource(MR.string.dev_menu_section_network))

    // Always visible — the production-captured last-known-good IP, so it's confirmable
    // without running the probe.
    val ipValue = if (lastKnownGoodIp != null) {
        val now = Clock.System.now().toEpochMilliseconds()
        "${lastKnownGoodIp.ip} (${formatAge(now - lastKnownGoodIp.resolvedAtMs)})"
    } else {
        stringResource(MR.string.dev_menu_network_last_good_ip_none)
    }
    SettingsRow(
        icon = Icons.Outlined.NetworkCheck,
        title = stringResource(MR.string.dev_menu_run_network_diagnostics),
        supportingText = stringResource(MR.string.dev_menu_network_last_good_ip, ipValue),
        action = SettingsRowAction.Invoke(onRun),
    )

    Column(
        modifier = Modifier.fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
    ) {
        if (isRunning) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            }
        }

        diagnostics?.let { d ->
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val serverLine = "Server: ${d.hostname}"
                    Text(
                        text = serverLine,
                        style = MaterialTheme.typography.titleSmall,
                    )

                    d.rungs.forEach { rung -> NetworkRungBlock(rung) }

                    if (d.captivePortalSuspected) {
                        Text(
                            text = stringResource(MR.string.dev_menu_network_captive_portal),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { onCopy(buildNetworkSnapshot(d)) }) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = stringResource(MR.string.dev_menu_network_copy),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = stringResource(MR.string.dev_menu_network_copy))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DevSectionHeader(title: String) {
    SettingsSectionHeader(
        title = title,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun DevFootnote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )
}

/** One resolution-ladder rung: a source header (resolve status + IP), then its connect stages. */
@Composable
private fun NetworkRungBlock(rung: ResolutionRung) {
    val rungLabel = when (rung.source) {
        ResolutionSource.SystemDns -> stringResource(MR.string.dev_menu_network_rung_system_dns)
        ResolutionSource.DoH -> stringResource(MR.string.dev_menu_network_rung_doh)
        ResolutionSource.LastKnownIp -> stringResource(MR.string.dev_menu_network_rung_last_ip)
    }
    val timing = rung.resolveMs?.let { " · ${it}ms" }.orEmpty()
    val header = "$rungLabel   ${rung.resolveStatus}$timing"
    val headerColor = when (rung.resolveStatus) {
        ProbeStatus.OK -> MaterialTheme.colorScheme.primary
        ProbeStatus.FAIL -> MaterialTheme.colorScheme.error
        ProbeStatus.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = header,
            style = MaterialTheme.typography.titleSmall,
            color = headerColor,
        )
        Text(
            text = rung.resolveDetail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        rung.stages.forEach { stage -> NetworkStageRow(stage) }
    }
}

@Composable
private fun NetworkStageRow(stage: ProbeStage) {
    val timing = stage.durationMs?.let { " · ${it}ms" }.orEmpty()
    val header = "    ${stage.name}   ${stage.status}$timing"
    val headerColor = when (stage.status) {
        ProbeStatus.OK -> MaterialTheme.colorScheme.primary
        ProbeStatus.FAIL -> MaterialTheme.colorScheme.error
        ProbeStatus.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column {
        Text(
            text = header,
            style = MaterialTheme.typography.bodyMedium,
            color = headerColor,
        )
        val indentedDetail = "    ${stage.detail}"
        Text(
            text = indentedDetail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Compact human age for the last-known-IP capture time (dev-only, not localized). */
private fun formatAge(ms: Long): String = when {
    ms < 0 -> "just now"
    ms < 60_000 -> "just now"
    ms < 3_600_000 -> "${ms / 60_000}m ago"
    ms < 86_400_000 -> "${ms / 3_600_000}h ago"
    else -> "${ms / 86_400_000}d ago"
}

/** Plain-text snapshot of a probe run for the clipboard / issue paste. */
private fun buildNetworkSnapshot(d: NetworkDiagnostics): String = buildString {
    appendLine("Network diagnostics — ${d.hostname}")
    d.rungs.forEach { rung ->
        val rungTiming = rung.resolveMs?.let { " (${it}ms)" }.orEmpty()
        appendLine("[${rung.source}] ${rung.resolveStatus}$rungTiming — ${rung.resolveDetail}")
        rung.stages.forEach { s ->
            val timing = s.durationMs?.let { " (${it}ms)" }.orEmpty()
            appendLine("  - ${s.name}: ${s.status}$timing — ${s.detail}")
        }
    }
    if (d.captivePortalSuspected) appendLine("Captive portal suspected")
    if (!d.supported) appendLine("(Network diagnostics unsupported on this platform)")
}

private data class CameraCaptureResult(val name: String?, val sizeBytes: Long, val contentType: String?) {
    companion object {
        suspend fun of(file: PlatformFile?): CameraCaptureResult = withContext(Dispatchers.Default) {
            if (file == null) CameraCaptureResult(null, 0L, null)
            else CameraCaptureResult(file.name, file.size(), file.contentType())
        }
    }
}

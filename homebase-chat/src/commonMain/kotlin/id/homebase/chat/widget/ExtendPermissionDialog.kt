package id.homebase.chat.widget

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Logger
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.core.config.photosLabeledDrive
import id.homebase.core.util.getUriHandler
import id.homebase.core.widget.ReportOverlay
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.permissions_extend
import id.homebase.resources.permissions_missing_body
import id.homebase.resources.permissions_missing_reasons_body
import id.homebase.resources.permissions_reason_photos
import id.homebase.resources.permissions_missing_title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// Why each drive's access is asked for, by alias.
private val driveAccessReasons: Map<String, StringResource> = mapOf(
    photosLabeledDrive.drive.alias.toString() to MR.string.permissions_reason_photos,
)

/**
 * A composable that observes the [ExtendPermissionViewModel] and shows an alert dialog when the app
 * is missing required permissions.
 *
 * This is the KMP equivalent of the React Native `ExtendPermissionDialog` component. Place this
 * once in the main authenticated screen (e.g. ConversationListScreen) so the check runs on app
 * startup.
 */
@Composable
fun ExtendPermissionDialog(
    viewModel: ExtendPermissionViewModel,
    onCancel: (() -> Unit)? = null,
    onOpenedOwnerConsole: (() -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()

    LaunchedEffect(uiState) {
        Logger.i(tag = "ExtendPermissionDialog") {
            "uiState observed: ${uiState::class.simpleName} (vm=${viewModel.hashCode()})"
        }
    }

    val state = uiState
    if (state is ExtendPermissionUiState.ShowDialog) {
        ExtendPermissionAlert(
            state = state,
            onExtend = {
                viewModel.buildExtendPermissionUrl()?.let {
                    uriHandler.openUrl(it)
                    onOpenedOwnerConsole?.invoke()
                }
                viewModel.dismissDialog()
            },
            onCancel = {
                viewModel.cancelDialog()
                onCancel?.invoke()
            },
        )
    }
}

/** Why each missing drive is asked for; none unless every missing drive has a reason and nothing else is missing: a list of some would hide the rest. */
fun ExtendPermissionUiState.ShowDialog.reasons(): List<StringResource> =
    missingDriveAliases.map { driveAccessReasons[it] }.takeIf { it.isNotEmpty() && null !in it && !missingAppPermissions }.orEmpty().filterNotNull().distinct()

/** The dialog asking for what [state] says is missing; its owner decides when it shows. */
@Composable
fun ExtendPermissionAlert(state: ExtendPermissionUiState.ShowDialog, onExtend: () -> Unit, onCancel: () -> Unit) {
    ReportOverlay()
    val reasons = state.reasons().map { stringResource(it) }
    val body = if (reasons.isEmpty()) {
        stringResource(MR.string.permissions_missing_body, state.appName)
    } else {
        (listOf(stringResource(MR.string.permissions_missing_reasons_body, state.appName)) + reasons).joinToString("\n")
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(MR.string.permissions_missing_title)) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onExtend) { Text(stringResource(MR.string.permissions_extend)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(MR.string.cancel)) } },
    )
}

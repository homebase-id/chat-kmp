package id.homebase.core.ui.screens.moments

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.moments.MomentsPreferences
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.resources.MR
import id.homebase.resources.moments_moved_body
import id.homebase.resources.moments_moved_ok
import id.homebase.resources.moments_moved_title
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Once, for someone who used the Moments app: where moments went. */
@Composable
internal fun MomentsMovedNotice() {
    val preferences = koinInject<MomentsPreferences>()
    val shown by preferences.movedNoticeShown.collectAsStateWithLifecycle()
    if (!shown) MomentsMovedDialog(preferences)
}

@Composable
private fun MomentsMovedDialog(preferences: MomentsPreferences) {
    val activation = koinInject<OptionalDriveActivation>()
    // The Moments drive is only ever switched on by setting up the Moments app.
    val usedMomentsApp by remember(activation) { activation.isActivatedFlow(momentsLabeledDrive) }
        .collectAsStateWithLifecycle(remember(activation) { activation.isActivated(momentsLabeledDrive) })
    if (!usedMomentsApp) return
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = { scope.launch { preferences.setMovedNoticeShown() } }
    AlertDialog(
        onDismissRequest = dismiss,
        icon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
        title = { Text(stringResource(MR.string.moments_moved_title)) },
        text = { Text(stringResource(MR.string.moments_moved_body)) },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(MR.string.moments_moved_ok)) } },
    )
}

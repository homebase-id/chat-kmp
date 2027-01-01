package id.homebase.core.ui.screens.nudge

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.services.calling.CallService
import id.homebase.chat.services.calling.callActiveChanges
import id.homebase.core.updater.UpdatePrompt
import id.homebase.core.widget.BusyLabel
import id.homebase.resources.MR
import id.homebase.resources.update_prompt_action
import id.homebase.resources.update_prompt_card_body
import id.homebase.resources.update_prompt_card_title
import id.homebase.resources.update_prompt_dialog_body
import id.homebase.resources.update_prompt_dialog_title
import id.homebase.resources.update_prompt_later
import id.homebase.resources.update_prompt_required_body
import id.homebase.resources.update_prompt_required_title
import id.homebase.resources.update_prompt_starting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.stringResource

@Composable
fun AppUpdateCard(visible: Boolean, starting: Boolean, onUpdate: () -> Unit, onLater: () -> Unit, modifier: Modifier = Modifier) {
    FloatingNudge(visible = visible, modifier = modifier) {
        FloatingNudgeCard(
            icon = Icons.Outlined.SystemUpdateAlt,
            title = stringResource(MR.string.update_prompt_card_title),
            body = stringResource(MR.string.update_prompt_card_body),
            action = stringResource(MR.string.update_prompt_action),
            later = stringResource(MR.string.update_prompt_later),
            onAction = onUpdate,
            onLater = onLater,
            enabled = !starting,
            actionLabel = { UpdateNowLabel(starting) },
        )
    }
}

@Composable
fun AppUpdateDialogHost(
    prompt: UpdatePrompt,
    onTopLevelScreen: Boolean,
    dataUpgradeDialog: Boolean,
    callService: CallService?,
    starting: Boolean,
    onUpdate: () -> Unit,
    onLater: () -> Unit,
) {
    val callActive by remember(callService) { callService?.state?.callActiveChanges() ?: flowOf(false) }
        .collectAsStateWithLifecycle(callService?.state?.value?.isActive == true)
    if (showsUpdateDialog(prompt, onTopLevelScreen, dataUpgradeDialog, callActive)) {
        AppUpdateDialog(required = prompt == UpdatePrompt.Required, starting = starting, onUpdate = onUpdate, onLater = onLater)
    }
}

internal fun showsUpdateDialog(prompt: UpdatePrompt, onTopLevelScreen: Boolean, dataUpgradeDialog: Boolean, callActive: Boolean): Boolean =
    requiredUpdateShows(prompt, callActive) ||
        prompt == UpdatePrompt.Dialog && onTopLevelScreen && !dataUpgradeDialog && !callActive

internal fun requiredUpdateShows(prompt: UpdatePrompt, callActive: Boolean): Boolean = prompt == UpdatePrompt.Required && !callActive

/** Waits while the required dialog shows: on desktop a pane opened now would land on top of it. */
internal suspend fun awaitNoRequiredUpdate(prompts: Flow<UpdatePrompt>, callActive: Flow<Boolean>) {
    combine(prompts, callActive, ::requiredUpdateShows).first { !it }
}

@Composable
internal fun AppUpdateDialog(required: Boolean, starting: Boolean, onUpdate: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        // Only the buttons answer it, so a stray tap outside doesn't put it off for a day.
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        icon = { Icon(Icons.Outlined.SystemUpdateAlt, contentDescription = null) },
        title = { Text(stringResource(if (required) MR.string.update_prompt_required_title else MR.string.update_prompt_dialog_title)) },
        text = { Text(stringResource(if (required) MR.string.update_prompt_required_body else MR.string.update_prompt_dialog_body)) },
        confirmButton = { TextButton(onClick = onUpdate, enabled = !starting) { UpdateNowLabel(starting) } },
        dismissButton = if (required) null else {
            { TextButton(onClick = onLater, enabled = !starting) { Text(stringResource(MR.string.update_prompt_later)) } }
        },
    )
}

@Composable
private fun UpdateNowLabel(starting: Boolean) = BusyLabel(starting, MR.string.update_prompt_action, MR.string.update_prompt_starting)

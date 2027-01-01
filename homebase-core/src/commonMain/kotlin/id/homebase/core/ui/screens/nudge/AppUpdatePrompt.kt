package id.homebase.core.ui.screens.nudge

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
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

/** Shows for [UpdatePrompt.Dialog] and [UpdatePrompt.Required]; the second can't be put away. */
@Composable
fun AppUpdateDialog(prompt: UpdatePrompt, starting: Boolean, onUpdate: () -> Unit, onLater: () -> Unit) {
    val required = when (prompt) {
        UpdatePrompt.Dialog -> false
        UpdatePrompt.Required -> true
        else -> return
    }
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

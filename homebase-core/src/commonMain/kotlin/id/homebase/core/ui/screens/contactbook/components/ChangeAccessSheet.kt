package id.homebase.core.ui.screens.contactbook.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.screens.contactbook.ReviewCircleGroups
import id.homebase.core.ui.screens.contactbook.detail.AccessEditAction
import id.homebase.core.ui.screens.contactbook.detail.AccessEditState
import id.homebase.core.ui.screens.contactbook.rememberNewCircleAction
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.BusyLabel
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.contact_access_choose
import id.homebase.resources.contact_access_choose_desc
import id.homebase.resources.contact_access_current
import id.homebase.resources.contact_access_failed
import id.homebase.resources.contact_access_just_chat_unlisted
import id.homebase.resources.contact_access_remove_body
import id.homebase.resources.contact_access_remove_title
import id.homebase.resources.contact_access_unlisted
import id.homebase.resources.contact_review_chat_only_hint
import id.homebase.resources.contact_review_just_chat
import id.homebase.resources.contact_unreview_unnamed_circle
import id.homebase.resources.contactbook_edit_saving
import id.homebase.resources.remove
import id.homebase.resources.save
import org.jetbrains.compose.resources.stringResource

/** The review's sheet for a contact already reviewed: what they have can be taken away as well as added to. */
@Composable
fun ChangeAccessSheet(
    displayName: String,
    odinId: String?,
    avatar: (@Composable () -> Unit)?,
    groups: ReviewCircleGroups,
    unlistedCircles: List<String>,
    connectedAtMs: Long?,
    introducedBy: String?,
    state: AccessEditState,
    onAction: (AccessEditAction) -> Unit,
) {
    AdaptiveSheet(
        onDismiss = { onAction(AccessEditAction.Dismissed) },
        dismissible = !state.isSubmitting,
        expandFully = true,
        maxWidth = 680.dp,
    ) {
        LaunchedEffect(state.done) { if (state.done) dismiss() }
        ChangeAccessContent(
            displayName = displayName,
            odinId = odinId,
            avatar = avatar,
            groups = groups,
            unlistedCircles = unlistedCircles,
            connectedAtMs = connectedAtMs,
            introducedBy = introducedBy,
            state = state,
            onAction = onAction,
            onNewCircle = rememberNewCircleAction { onAction(AccessEditAction.CircleCreated(it)) },
            onCancel = { dismiss() },
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 20.dp, bottom = 24.dp),
        )
    }
}

@Composable
internal fun ChangeAccessContent(
    displayName: String,
    odinId: String?,
    avatar: (@Composable () -> Unit)?,
    groups: ReviewCircleGroups,
    unlistedCircles: List<String>,
    connectedAtMs: Long?,
    introducedBy: String?,
    state: AccessEditState,
    onAction: (AccessEditAction) -> Unit,
    onNewCircle: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = !state.isSubmitting
    val unlisted = joinedCircleNames(unlistedCircles)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ReviewPersonHeader(
            displayName = displayName,
            odinId = odinId,
            avatar = avatar,
            subtitle = connectionFacts(connectedAtMs, introducedBy),
        )

        if (!state.showingCircles) {
            ReviewChoiceCard(
                icon = Icons.Outlined.ChatBubbleOutline,
                title = stringResource(MR.string.contact_review_just_chat),
                description = if (unlisted.isEmpty()) stringResource(MR.string.contact_review_chat_only_hint)
                else stringResource(MR.string.contact_access_just_chat_unlisted, unlisted),
                enabled = enabled,
                onClick = { onAction(AccessEditAction.JustChat) },
                trailing = when {
                    state.isSubmitting -> {
                        { CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp) }
                    }
                    state.held.isEmpty() -> {
                        { CurrentLabel() }
                    }
                    else -> null
                },
            )
            ReviewChoiceCard(
                icon = Icons.Outlined.Groups,
                title = stringResource(MR.string.contact_access_choose),
                description = stringResource(MR.string.contact_access_choose_desc),
                enabled = enabled,
                onClick = { onAction(AccessEditAction.ShowCircles(true)) },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.held.isNotEmpty()) CurrentLabel()
                        Icon(imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                    }
                },
            )
        } else {
            ReviewBackButton(enabled = enabled, onClick = { onAction(AccessEditAction.ShowCircles(false)) })
            CircleSections(
                displayName = displayName,
                groups = groups,
                alreadyHeldCircleIds = state.held,
                selected = state.selected,
                isSubmitting = state.isSubmitting,
                onToggle = { onAction(AccessEditAction.Toggle(it)) },
                onNewCircle = onNewCircle,
                removable = true,
                footnote = when {
                    unlisted.isNotEmpty() -> stringResource(MR.string.contact_access_unlisted, unlisted)
                    state.selected.isEmpty() -> stringResource(MR.string.contact_review_chat_only_hint)
                    else -> null
                },
            )
        }

        state.failure?.let { failure ->
            Text(
                text = stringResource(MR.string.contact_access_failed, joinedCircleNames(failure.names), failure.reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        if (state.showingCircles) {
            Button(
                onClick = { onAction(AccessEditAction.Save) },
                enabled = enabled && !state.change.isEmpty,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            ) {
                BusyLabel(state.isSubmitting, MR.string.save, MR.string.contactbook_edit_saving)
            }
        }
        TextButton(onClick = onCancel, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(MR.string.cancel))
        }
    }

    state.confirming?.takeIf { it.remove.isNotEmpty() }?.let { change ->
        AlertDialog(
            onDismissRequest = { onAction(AccessEditAction.CancelRemoval) },
            title = { Text(stringResource(MR.string.contact_access_remove_title)) },
            text = {
                Text(
                    text = stringResource(MR.string.contact_access_remove_body, displayName, joinedCircleNames(groups.namesOf(change.remove))),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onAction(AccessEditAction.ConfirmRemoval) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(MR.string.remove)) }
            },
            dismissButton = {
                TextButton(onClick = { onAction(AccessEditAction.CancelRemoval) }) { Text(stringResource(MR.string.cancel)) }
            },
        )
    }
}

@Composable
private fun CurrentLabel() {
    Text(
        text = stringResource(MR.string.contact_access_current),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun joinedCircleNames(names: List<String>): String {
    val unnamed = stringResource(MR.string.contact_unreview_unnamed_circle)
    return names.joinToString { it.ifBlank { unnamed } }
}

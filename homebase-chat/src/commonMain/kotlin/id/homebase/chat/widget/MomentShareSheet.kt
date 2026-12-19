package id.homebase.chat.widget

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.FailureKind
import id.homebase.chat.conversationlist.label
import id.homebase.chat.moments.MomentShareEvent
import id.homebase.chat.moments.MomentShareUiState
import id.homebase.chat.moments.MomentShareViewModel
import id.homebase.resources.chat_moment_share_busy
import id.homebase.resources.chat_moment_share_failed
import id.homebase.resources.chat_moment_share_sign_in
import id.homebase.resources.chat_moment_share_no_access
import id.homebase.resources.chat_moment_share_storage_full
import id.homebase.resources.chat_moment_share_unreachable
import id.homebase.resources.chat_moment_shared_in
import id.homebase.resources.chat_moment_source_gone
import id.homebase.resources.error_unknown
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.getPluralString
import id.homebase.resources.chat_moment_not_media
import id.homebase.resources.chat_moment_too_many
import id.homebase.resources.chat_moment_video_not_converted
import id.homebase.resources.chat_moment_signed_out
import id.homebase.resources.chat_moment_no_chats
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.conversationlist.matching
import id.homebase.chat.moments.MomentDescriptor
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.chat_moment_description
import id.homebase.resources.chat_moment_share_in
import id.homebase.resources.chat_moment_share_to
import id.homebase.resources.chat_moment_sharing
import id.homebase.resources.menu_back
import id.homebase.resources.share
import id.homebase.resources.you
import org.jetbrains.compose.resources.stringResource

/** [viewModel]'s sheet while it's open, a failure in it, and a success or refusal on [snackbar]; [onShared] once a moment has gone. */
@Composable
fun MomentShareHost(viewModel: MomentShareViewModel, snackbar: SnackbarHostState, onShared: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val shared by rememberUpdatedState(onShared)
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is MomentShareEvent.Shared -> shared()
                is MomentShareEvent.NotPhotoOrVideo, is MomentShareEvent.TooMany -> Unit
                // The open sheet shows it.
                MomentShareEvent.SourceGone, MomentShareEvent.VideoNotConverted, is MomentShareEvent.Failed -> return@collect
            }
            snackbar.showSnackbar(event.message())
        }
    }
    state?.let { MomentShareSheet(it, viewModel::choose, viewModel::share, viewModel::dismiss) }
}

suspend fun MomentShareEvent.message(): String = when (this) {
    is MomentShareEvent.Shared -> getString(MR.string.chat_moment_shared_in, recipient.label(getString(MR.string.you)))
    is MomentShareEvent.NotPhotoOrVideo -> getPluralString(MR.plurals.chat_moment_not_media, count, count)
    is MomentShareEvent.TooMany -> getString(MR.string.chat_moment_too_many, maxPhotos)
    MomentShareEvent.SourceGone -> getString(MR.string.chat_moment_source_gone)
    MomentShareEvent.VideoNotConverted -> getString(MR.string.chat_moment_video_not_converted)
    is MomentShareEvent.Failed -> when (kind) {
        FailureKind.Network -> getString(MR.string.chat_moment_share_unreachable)
        FailureKind.Server -> getString(MR.string.chat_moment_share_busy)
        FailureKind.SessionExpired, FailureKind.NoDriveKey -> getString(MR.string.chat_moment_share_sign_in)
        FailureKind.PermissionDenied -> getString(MR.string.chat_moment_share_no_access)
        FailureKind.StorageFull -> getString(MR.string.chat_moment_share_storage_full)
        else -> getString(MR.string.chat_moment_share_failed, reason ?: getString(MR.string.error_unknown))
    }
}

@Composable
private fun MomentShareSheet(
    state: MomentShareUiState,
    onChoose: (RecipientModel?) -> Unit,
    onShare: (description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val youLabel = stringResource(MR.string.you)
    val chosen = state.chosen
    val sending = state.sending
    AdaptiveSheet(onDismiss = onDismiss, dismissible = !sending, expandFully = true) {
        if (chosen == null) {
            val search = rememberTextFieldState()
            val recipients = state.recipients
            val shown = remember(search.text, recipients) { recipients?.matching(search.text.toString(), youLabel).orEmpty() }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    recipients == null -> CircularProgressIndicator(Modifier.padding(24.dp))
                    state.signedOut -> Text(stringResource(MR.string.chat_moment_signed_out), Modifier.padding(24.dp))
                    recipients.isEmpty() -> Text(stringResource(MR.string.chat_moment_no_chats), Modifier.padding(24.dp))
                }
                RecipientPicker(
                    title = stringResource(MR.string.chat_moment_share_to),
                    search = search,
                    recipientGroups = shown,
                    selectedRecipients = emptyList(),
                    listModifier = Modifier.weight(1f, fill = false),
                    onRecipientSelected = onChoose,
                )
            }
        } else {
            val description = rememberTextFieldState()
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 24.dp, bottom = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onChoose(null) }, enabled = !sending) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(MR.string.menu_back))
                    }
                    Text(
                        stringResource(MR.string.chat_moment_share_in, chosen.label(youLabel)),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                state.failure?.let { failure ->
                    val message by produceState("", failure) { value = failure.message() }
                    Text(
                        message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(start = 12.dp, top = 8.dp).testTag("momentShareFailure"),
                    )
                }
                @Suppress("DEPRECATION")
                OutlinedTextField(
                    state = description,
                    enabled = !sending,
                    label = { Text(stringResource(MR.string.chat_moment_description)) },
                    inputTransformation = InputTransformation.maxLength(MomentDescriptor.MAX_DESCRIPTION_CODEPOINTS),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp).testTag("momentShareDescription"),
                )
                Button(
                    onClick = { onShare(description.text.toString()) },
                    enabled = !sending,
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 16.dp).testTag("momentShareConfirm"),
                ) {
                    if (sending) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(MR.string.chat_moment_sharing))
                    } else {
                        Text(stringResource(MR.string.share))
                    }
                }
            }
        }
    }
}

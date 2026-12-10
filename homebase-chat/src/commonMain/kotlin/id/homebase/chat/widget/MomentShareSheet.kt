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
import id.homebase.chat.conversationlist.RecipientGroupModel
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

/** Share as moment from another app: a chat from [recipients], then an optional description; [chosen] null is the list. */
@Composable
fun MomentShareSheet(
    recipients: List<RecipientGroupModel>,
    chosen: RecipientModel?,
    sending: Boolean,
    onChoose: (RecipientModel?) -> Unit,
    onShare: (description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val youLabel = stringResource(MR.string.you)
    AdaptiveSheet(onDismiss = onDismiss, dismissible = !sending, expandFully = true) {
        if (chosen == null) {
            val search = rememberTextFieldState()
            val shown = remember(search.text, recipients) { recipients.matching(search.text.toString(), youLabel) }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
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

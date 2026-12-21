package id.homebase.core.ui.screens.card

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.profilecard.CardRecipients
import id.homebase.chat.conversationlist.matching
import id.homebase.chat.widget.RecipientPicker
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.profile_card_send_circle_note
import id.homebase.resources.profile_card_send_circle_unavailable
import id.homebase.resources.profile_card_send_no_chats
import id.homebase.resources.profile_card_send_title
import id.homebase.resources.profile_card_sending
import id.homebase.resources.send
import id.homebase.resources.you
import org.jetbrains.compose.resources.stringResource

// Nothing is chosen up front: each recipient is picked on purpose.
@Composable
internal fun CardSendPicker(
    recipients: CardRecipients?,
    circleLabel: String?,
    sending: Boolean,
    canSend: Boolean,
    onSend: (List<RecipientModel>) -> Unit,
    onDismiss: () -> Unit,
) {
    val groups = (recipients as? CardRecipients.Listed)?.groups
    val youLabel = stringResource(MR.string.you)
    val search = rememberTextFieldState()
    // By key: the live list rebuilds a chat's model whenever it changes, which would drop a tick held by value.
    val chosenKeys = remember { mutableStateListOf<String>() }
    val shown = remember(search.text, groups) { groups?.matching(search.text.toString(), youLabel).orEmpty() }
    val chosen by remember(groups) {
        derivedStateOf {
            val keys = chosenKeys.toHashSet()
            groups.orEmpty().flatMap { it.recipients }.filter { it.key in keys }.distinctBy { it.key }
        }
    }
    AdaptiveSheet(onDismiss = onDismiss, dismissible = !sending, expandFully = true) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            circleLabel?.let {
                Text(
                    stringResource(MR.string.profile_card_send_circle_note, it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
                )
            }
            when {
                recipients == null -> CircularProgressIndicator(Modifier.padding(24.dp))
                recipients is CardRecipients.CircleUnavailable -> Text(stringResource(MR.string.profile_card_send_circle_unavailable), Modifier.padding(24.dp))
                groups.isNullOrEmpty() -> Text(stringResource(MR.string.profile_card_send_no_chats), Modifier.padding(24.dp))
            }
            RecipientPicker(
                title = stringResource(MR.string.profile_card_send_title),
                search = search,
                recipientGroups = shown,
                selectedRecipients = chosen,
                listModifier = Modifier.weight(1f, fill = false),
                onRecipientSelected = { if (!sending && !chosenKeys.remove(it.key)) chosenKeys.add(it.key) },
            )
            Button(
                onClick = { onSend(chosen) },
                enabled = chosen.isNotEmpty() && !sending && canSend,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) {
                if (sending) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(MR.string.profile_card_sending))
                } else {
                    Text(stringResource(MR.string.send))
                }
            }
        }
    }
}

private val RecipientModel.key: String
    get() = when (this) {
        is RecipientModel.Conversation -> conversation.conversation.id.toString()
        is RecipientModel.Contact -> contact.odinId.domainName
    }

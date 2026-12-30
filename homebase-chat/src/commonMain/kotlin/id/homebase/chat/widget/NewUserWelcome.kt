package id.homebase.chat.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.initials
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.OwnerAvatar
import id.homebase.resources.MR
import id.homebase.resources.chat_contact_card_copy_identity
import id.homebase.resources.chat_welcome_add_contact
import id.homebase.resources.chat_welcome_body
import id.homebase.resources.chat_welcome_home
import id.homebase.resources.chat_welcome_home_named
import id.homebase.resources.contactbook_empty_invite
import org.jetbrains.compose.resources.stringResource

@Composable
fun NewUserWelcome(
    owner: OwnerSession,
    onCopyIdentity: (String) -> Unit,
    onInvite: (String) -> Unit,
    onAddContact: () -> Unit,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    haloSide: Dp = 136.dp,
    enter: Float = 1f,
) {
    val identity = owner.odinId.domainName
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        ConversationHalo(side = haloSide, enter = enter) {
            OwnerAvatar(
                odinId = owner.odinId,
                profileImageData = null,
                initials = owner.initials(),
                options = AvatarOptions(size = haloSide * HALO_DISC_FRACTION, fontSize = if (large) 34.sp else 24.sp),
                sharedTransitionScope = null,
                animatedVisibilityScope = null,
            )
        }
        Spacer(Modifier.height(if (large) 56.dp else 32.dp))
        val firstName = owner.firstName?.takeIf { it.isNotBlank() }
        Text(
            text = if (firstName == null) stringResource(MR.string.chat_welcome_home)
            else stringResource(MR.string.chat_welcome_home_named, firstName),
            style = if (large) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = identity,
                style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false).padding(vertical = 4.dp),
            )
            IconButton(onClick = { onCopyIdentity(identity) }) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(MR.string.chat_contact_card_copy_identity, identity),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(MR.string.chat_welcome_body),
            style = if (large) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = { onInvite(identity) },
            modifier = if (large) Modifier.height(48.dp) else Modifier.fillMaxWidth().height(48.dp),
        ) {
            Icon(Icons.Outlined.PersonAdd, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(MR.string.contactbook_empty_invite))
        }
        TextButton(onClick = onAddContact) {
            Text(stringResource(MR.string.chat_welcome_add_contact), textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun NewUserWelcomePane(
    owner: OwnerSession,
    onCopyIdentity: (String) -> Unit,
    onInvite: (String) -> Unit,
    onAddContact: () -> Unit,
) {
    val enter = rememberPaneEnterAlpha()
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest),
        contentAlignment = Alignment.Center,
    ) {
        val haloSide = paneHaloSide()
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // The halo's rings reach past its size; the scroll's edge would cut them.
            Spacer(Modifier.height(44.dp))
            NewUserWelcome(
                owner = owner,
                large = true,
                haloSide = haloSide,
                enter = enter.value,
                onCopyIdentity = onCopyIdentity,
                onInvite = onInvite,
                onAddContact = onAddContact,
                modifier = Modifier.widthIn(max = 520.dp).padding(32.dp).graphicsLayer { alpha = enter.value },
            )
            PanePrivacyNote(Modifier.graphicsLayer { alpha = enter.value })
        }
    }
}

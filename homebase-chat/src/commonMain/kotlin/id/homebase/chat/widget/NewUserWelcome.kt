package id.homebase.chat.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.initials
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.OwnerAvatar
import id.homebase.resources.MR
import id.homebase.resources.chat_welcome_add_contact
import id.homebase.resources.chat_welcome_body
import id.homebase.resources.chat_welcome_copy_identity
import id.homebase.resources.chat_welcome_identity
import id.homebase.resources.chat_welcome_title
import id.homebase.resources.contactbook_empty_invite
import org.jetbrains.compose.resources.stringResource

@Composable
fun NewUserWelcome(
    owner: OwnerSession,
    large: Boolean,
    onCopyIdentity: (String) -> Unit,
    onInvite: (String) -> Unit,
    onAddContact: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val identity = owner.odinId.domainName
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        OwnerAvatar(
            odinId = owner.odinId,
            profileImageData = null,
            initials = owner.initials(),
            options = if (large) AvatarOptions(size = 104.dp, fontSize = 34.sp) else AvatarOptions(size = 72.dp, fontSize = 24.sp),
            sharedTransitionScope = null,
            animatedVisibilityScope = null,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(MR.string.chat_welcome_identity),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = identity,
                style = if (large) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false).padding(vertical = 4.dp),
            )
            IconButton(onClick = { onCopyIdentity(identity) }) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(MR.string.chat_welcome_copy_identity),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        val pitch = if (large) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium
        Text(
            text = stringResource(MR.string.chat_welcome_title),
            style = pitch,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(MR.string.chat_welcome_body),
            style = pitch,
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
        Box(Modifier.verticalScroll(rememberScrollState())) {
            NewUserWelcome(
                owner = owner,
                large = true,
                onCopyIdentity = onCopyIdentity,
                onInvite = onInvite,
                onAddContact = onAddContact,
                modifier = Modifier.widthIn(max = 520.dp).padding(32.dp).graphicsLayer { alpha = enter.value },
            )
        }
        if (maxHeight >= 560.dp) {
            PanePrivacyNote(Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = enter.value })
        }
    }
}

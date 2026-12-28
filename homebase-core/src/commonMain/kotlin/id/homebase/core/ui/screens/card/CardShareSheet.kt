package id.homebase.core.ui.screens.card

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.homebase.core.share.ShareDestination
import id.homebase.core.share.ShareSheet
import id.homebase.core.share.ShareSheetRow
import id.homebase.core.share.shareDestinationRow
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.close
import id.homebase.resources.profile_card_share_circle_note
import id.homebase.resources.profile_card_share_copy_link
import id.homebase.resources.profile_card_share_in_chat
import id.homebase.resources.profile_card_share_in_chat_subtitle
import id.homebase.resources.profile_card_share_other_apps
import id.homebase.resources.profile_card_share_qr
import id.homebase.resources.profile_card_share_qr_description
import id.homebase.resources.profile_card_share_qr_title
import id.homebase.resources.profile_card_share_save_picture
import id.homebase.resources.profile_card_share_title
import id.homebase.resources.profile_card_viewer_share_circle_note
import id.homebase.resources.profile_card_viewer_share_title
import io.github.alexzhirkevich.qrose.options.QrBrush
import io.github.alexzhirkevich.qrose.options.QrColors
import io.github.alexzhirkevich.qrose.options.solid
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import org.jetbrains.compose.resources.stringResource

private val QR_SIZE = 240.dp

// [circleLabel] is set for a circle card, whose link and picture reach everyone else as the public card.
// No moment or post for it: neither can be limited to the circle, and both would show the public card.
@Composable
internal fun CardShareSheet(
    link: String,
    circleLabel: String?,
    canExport: Boolean,
    inAppDestinations: List<ShareDestination>,
    saveInsteadOfShare: Boolean,
    onShareInApp: (ShareDestination) -> Unit,
    onCopyLink: () -> Unit,
    onShowQr: () -> Unit,
    onOtherApps: () -> Unit,
    onSendInChat: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val inApp = if (circleLabel == null) inAppDestinations else emptyList()
    val chats = listOfNotNull(
        onSendInChat?.let {
            ShareSheetRow(
                Icons.AutoMirrored.Outlined.Chat,
                stringResource(MR.string.profile_card_share_in_chat),
                stringResource(MR.string.profile_card_share_in_chat_subtitle),
                enabled = canExport,
                onClick = it,
            )
        },
    )
    val rows = chats + inApp.map { shareDestinationRow(it, enabled = canExport) { onShareInApp(it) } } + listOf(
        ShareSheetRow(Icons.Outlined.ContentCopy, stringResource(MR.string.profile_card_share_copy_link), inTap = true, onClick = onCopyLink),
        ShareSheetRow(Icons.Outlined.QrCode2, stringResource(MR.string.profile_card_share_qr), onClick = onShowQr),
        ShareSheetRow(
            icon = if (saveInsteadOfShare) Icons.Outlined.Download else Icons.Outlined.Share,
            title = stringResource(if (saveInsteadOfShare) MR.string.profile_card_share_save_picture else MR.string.profile_card_share_other_apps),
            enabled = canExport,
            onClick = onOtherApps,
        ),
    )
    ShareSheet(title = stringResource(MR.string.profile_card_share_title), rows = rows, onDismiss = onDismiss) {
        Text(
            text = link,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
        circleLabel?.let { CircleNote(stringResource(MR.string.profile_card_share_circle_note, it), Modifier.padding(top = 12.dp)) }
    }
}

/** Sharing someone else's card: only its link, since the picture is theirs to send. */
@Composable
internal fun PeerCardShareSheet(link: String, name: String, isCircleCard: Boolean, onCopyLink: () -> Unit, onShowQr: () -> Unit, onDismiss: () -> Unit) {
    val rows = listOf(
        ShareSheetRow(Icons.Outlined.ContentCopy, stringResource(MR.string.profile_card_share_copy_link), inTap = true, onClick = onCopyLink),
        ShareSheetRow(Icons.Outlined.QrCode2, stringResource(MR.string.profile_card_share_qr), onClick = onShowQr),
    )
    ShareSheet(title = stringResource(MR.string.profile_card_viewer_share_title, name), rows = rows, onDismiss = onDismiss) {
        Text(
            text = link,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
        if (isCircleCard) CircleNote(stringResource(MR.string.profile_card_viewer_share_circle_note, name), Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun CircleNote(text: String, modifier: Modifier = Modifier) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Icon(Icons.Outlined.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Composable
internal fun CardQrSheet(link: String, onDismiss: () -> Unit, title: String = stringResource(MR.string.profile_card_share_qr_title)) {
    AdaptiveSheet(onDismiss = onDismiss) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            // A scanner wants dark modules on a light ground, so the code keeps the light scheme in a dark theme too.
            HomebaseTheme(darkTheme = false, updatesSystemChrome = false) {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
                    val ink = MaterialTheme.colorScheme.onSurface
                    val colors = remember(ink) { QrColors(dark = QrBrush.solid(ink)) }
                    Image(
                        painter = rememberQrCodePainter(data = link, colors = colors),
                        contentDescription = stringResource(MR.string.profile_card_share_qr_description, link),
                        modifier = Modifier.padding(20.dp).size(QR_SIZE),
                    )
                }
            }
            SelectionContainer {
                Text(text = link, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            }
            if (isDialog) {
                TextButton(onClick = { dismiss() }, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(MR.string.close))
                }
            }
        }
    }
}

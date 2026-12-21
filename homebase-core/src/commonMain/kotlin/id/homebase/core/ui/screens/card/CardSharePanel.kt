@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package id.homebase.core.ui.screens.card

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.menu_back
import id.homebase.resources.profile_card_share_circle_note
import id.homebase.resources.profile_card_share_copy_link
import id.homebase.resources.profile_card_share_link
import id.homebase.resources.profile_card_share_picture
import id.homebase.resources.profile_card_share_qr
import id.homebase.resources.profile_card_share_qr_description
import id.homebase.resources.profile_card_share_qr_title
import id.homebase.resources.profile_card_share_save_picture
import id.homebase.resources.profile_card_share_title
import io.github.alexzhirkevich.qrose.options.QrBrush
import io.github.alexzhirkevich.qrose.options.QrColors
import io.github.alexzhirkevich.qrose.options.solid
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import org.jetbrains.compose.resources.stringResource

private val QR_SIZE = 240.dp

// [circleLabel] is set for a circle card, whose link and picture reach everyone else as the public card.
@Composable
internal fun CardSharePanel(
    link: String,
    circleLabel: String?,
    canSharePicture: Boolean,
    saveInsteadOfShare: Boolean,
    onShareLink: (() -> Unit)?,
    onCopyLink: () -> Unit,
    onSharePicture: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showQr by rememberSaveable { mutableStateOf(false) }
    AdaptiveSheet(onDismiss = onDismiss) {
        // iOS presents its share menu from the root view, so the panel leaves before the action runs.
        val leaveThen: (() -> Unit) -> () -> Unit = { action -> { dismiss { onDismiss(); action() } } }
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = showQr,
            transitionSpec = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) },
        ) { qr ->
            if (qr) {
                CardQrPage(link = link, onBack = { showQr = false })
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(MR.string.profile_card_share_title),
                            style = MaterialTheme.typography.headlineSmallEmphasized,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = link,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    circleLabel?.let { CircleNote(it) }
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Column(modifier = Modifier.padding(vertical = 8.dp)) {
                            onShareLink?.let { share ->
                                ShareRow(Icons.Outlined.Share, stringResource(MR.string.profile_card_share_link), onClick = leaveThen(share))
                            }
                            ShareRow(Icons.Outlined.ContentCopy, stringResource(MR.string.profile_card_share_copy_link), onClick = leaveThen(onCopyLink))
                            ShareRow(Icons.Outlined.QrCode2, stringResource(MR.string.profile_card_share_qr), onClick = { showQr = true })
                            ShareRow(
                                icon = if (saveInsteadOfShare) Icons.Outlined.Download else Icons.Outlined.Image,
                                label = stringResource(if (saveInsteadOfShare) MR.string.profile_card_share_save_picture else MR.string.profile_card_share_picture),
                                enabled = canSharePicture,
                                onClick = leaveThen(onSharePicture),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CircleNote(circleLabel: String) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Icon(Icons.Outlined.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Text(
                text = stringResource(MR.string.profile_card_share_circle_note, circleLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Composable
private fun ShareRow(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val alpha = if (enabled) 1f else 0.38f
    ListItem(
        headlineContent = { Text(label, style = MaterialTheme.typography.titleMedium) },
        leadingContent = { Icon(icon, contentDescription = null) },
        colors = ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            headlineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
        ),
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
private fun CardQrPage(link: String, onBack: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 12.dp, end = 24.dp, bottom = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(MR.string.menu_back))
            }
            Text(
                text = stringResource(MR.string.profile_card_share_qr_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        }
        // A scanner wants dark modules on a light ground, so the code keeps the light scheme in a dark theme too.
        HomebaseTheme(darkTheme = false, updatesSystemChrome = false) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
                Image(
                    painter = rememberQrCodePainter(
                        data = link,
                        colors = QrColors(dark = QrBrush.solid(MaterialTheme.colorScheme.onSurface)),
                    ),
                    contentDescription = stringResource(MR.string.profile_card_share_qr_description, link),
                    modifier = Modifier.padding(20.dp).size(QR_SIZE),
                )
            }
        }
        SelectionContainer {
            Text(
                text = link,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
    }
}

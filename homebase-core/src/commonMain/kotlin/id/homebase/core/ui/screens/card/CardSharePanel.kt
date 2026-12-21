@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package id.homebase.core.ui.screens.card

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.screens.profile.PanelHeader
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

private class ShareAction(val icon: ImageVector, val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

// [circleLabel] is set for a circle card, whose link and picture reach everyone else as the public card.
@Composable
internal fun CardSharePanel(
    link: String,
    circleLabel: String?,
    canSharePicture: Boolean,
    saveInsteadOfShare: Boolean,
    onShareLink: () -> Unit,
    onCopyLink: () -> Unit,
    onSharePicture: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showQr by rememberSaveable { mutableStateOf(false) }
    AdaptiveSheet(onDismiss = onDismiss) {
        // iOS presents its share menu from the root view, so the panel leaves before the action runs.
        fun leaveThen(action: () -> Unit): () -> Unit = { dismiss { onDismiss(); action() } }
        val actions = listOfNotNull(
            ShareAction(Icons.Outlined.Share, stringResource(MR.string.profile_card_share_link), onClick = leaveThen(onShareLink))
                .takeUnless { saveInsteadOfShare },
            // In the tap itself: a browser allows a clipboard write only during the gesture.
            ShareAction(Icons.Outlined.ContentCopy, stringResource(MR.string.profile_card_share_copy_link)) { onCopyLink(); dismiss() },
            ShareAction(Icons.Outlined.QrCode2, stringResource(MR.string.profile_card_share_qr), onClick = { showQr = true }),
            ShareAction(
                icon = if (saveInsteadOfShare) Icons.Outlined.Download else Icons.Outlined.Image,
                label = stringResource(if (saveInsteadOfShare) MR.string.profile_card_share_save_picture else MR.string.profile_card_share_picture),
                enabled = canSharePicture,
                onClick = leaveThen(onSharePicture),
            ),
        )
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = showQr,
            transitionSpec = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) },
        ) { qr ->
            if (qr) CardQrPage(link = link, onBack = { showQr = false }) else CardShareOptions(link, circleLabel, actions)
        }
    }
}

@Composable
private fun CardShareOptions(link: String, circleLabel: String?, actions: List<ShareAction>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(ROW_GAP),
    ) {
        PanelHeader(
            icon = Icons.Outlined.Share,
            title = stringResource(MR.string.profile_card_share_title),
            subtitle = link,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        circleLabel?.let { CircleNote(it, Modifier.padding(bottom = 12.dp)) }
        actions.forEachIndexed { index, action ->
            Surface(
                onClick = action.onClick,
                enabled = action.enabled,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = groupedShape(index, actions.size),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .alpha(if (action.enabled) 1f else DISABLED_ALPHA),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BADGE_GAP),
                ) {
                    Icon(action.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(action.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

private const val DISABLED_ALPHA = 0.38f

@Composable
private fun CircleNote(circleLabel: String, modifier: Modifier = Modifier) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = modifier) {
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
            Text(
                text = link,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
    }
}

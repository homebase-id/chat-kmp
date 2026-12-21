@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package id.homebase.core.ui.screens.card

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Web
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.widget.WithTooltip
import id.homebase.core.widget.connectedButtonShapes
import id.homebase.resources.MR
import id.homebase.resources.profile_card_link_image_choose
import id.homebase.resources.profile_card_link_image_from_page
import id.homebase.resources.profile_card_link_image_none
import id.homebase.resources.profile_card_link_image_page
import id.homebase.resources.profile_card_link_image_picked
import id.homebase.resources.profile_card_link_image_preview
import id.homebase.resources.profile_card_link_image_remove
import id.homebase.resources.profile_card_link_image_removed
import id.homebase.resources.profile_card_link_image_set
import id.homebase.resources.profile_card_link_look
import id.homebase.resources.profile_card_link_look_auto
import id.homebase.resources.profile_card_link_look_auto_desc
import id.homebase.resources.profile_card_link_look_icon
import id.homebase.resources.profile_card_link_look_icon_desc
import id.homebase.resources.profile_card_link_look_none
import id.homebase.resources.profile_card_link_look_none_desc
import id.homebase.resources.profile_card_link_look_thumb
import id.homebase.resources.profile_card_link_look_thumb_desc
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import io.github.vinceglb.filekit.readBytes
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp

private val LINK_THUMB_PREVIEW = 64.dp

private val STYLE_LABELS = mapOf(
    CardLinkLook.AUTO to (MR.string.profile_card_link_look_auto to MR.string.profile_card_link_look_auto_desc),
    CardLinkLook.THUMB to (MR.string.profile_card_link_look_thumb to MR.string.profile_card_link_look_thumb_desc),
    CardLinkLook.ICON to (MR.string.profile_card_link_look_icon to MR.string.profile_card_link_look_icon_desc),
    CardLinkLook.NONE to (MR.string.profile_card_link_look_none to MR.string.profile_card_link_look_none_desc),
)

/** How the link is drawn on a card; [style] and [icon] are the raw stored values, so one this app doesn't know is kept until changed. */
@Composable
internal fun LinkLookSection(
    style: String?,
    icon: String?,
    hasThumb: Boolean,
    thumbImage: HomebaseImageData?,
    thumb: LinkThumbEdit?,
    canUsePage: Boolean,
    onStyle: (String) -> Unit,
    onIcon: (String) -> Unit,
    onThumb: (LinkThumbEdit) -> Unit,
) {
    val shown = CardLinkLook.styleOf(style)
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(MR.string.profile_card_link_look),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.semantics { heading() },
        )
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            CardLinkLook.STYLES.forEachIndexed { index, option ->
                ToggleButton(
                    checked = option == shown,
                    onCheckedChange = { onStyle(option) },
                    shapes = connectedButtonShapes(index, CardLinkLook.STYLES.size),
                    modifier = Modifier.weight(1f).testTag("link_look_$option"),
                ) {
                    Text(stringResource(STYLE_LABELS.getValue(option).first), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Text(
            text = stringResource(STYLE_LABELS.getValue(shown).second),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        when (shown) {
            CardLinkLook.ICON -> IconGrid(selected = icon, onIcon = onIcon)
            CardLinkLook.THUMB -> ThumbControls(hasThumb = hasThumb, thumbImage = thumbImage, thumb = thumb, canUsePage = canUsePage, onThumb = onThumb)
        }
    }
}

@Composable
private fun IconGrid(selected: String?, onIcon: (String) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CardLinkLook.ICONS.forEach { option ->
            val label = stringResource(option.label)
            WithTooltip(label) {
                FilledIconToggleButton(
                    checked = option.name == selected,
                    onCheckedChange = { onIcon(option.name) },
                    modifier = Modifier.testTag("link_icon_${option.name}"),
                ) {
                    Icon(option.vector, contentDescription = label)
                }
            }
        }
    }
}

@Composable
private fun ThumbControls(hasThumb: Boolean, thumbImage: HomebaseImageData?, thumb: LinkThumbEdit?, canUsePage: Boolean, onThumb: (LinkThumbEdit) -> Unit) {
    val picker = rememberFilePickerLauncher(type = FileKitType.Image) { file ->
        if (file != null) onThumb(LinkThumbEdit.Picked { file.readBytes() })
    }
    val status = when (thumb) {
        is LinkThumbEdit.Picked -> MR.string.profile_card_link_image_picked
        LinkThumbEdit.FromPage -> MR.string.profile_card_link_image_from_page
        LinkThumbEdit.Removed -> MR.string.profile_card_link_image_removed
        null -> if (hasThumb) MR.string.profile_card_link_image_set else MR.string.profile_card_link_image_none
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (thumb == null && thumbImage != null) {
            HomebaseImage(
                imageData = thumbImage,
                contentDescription = stringResource(MR.string.profile_card_link_image_preview),
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(LINK_THUMB_PREVIEW).clip(MaterialTheme.shapes.small).testTag("link_image_preview"),
            )
        }
        Text(text = stringResource(status), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { picker.launch() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.testTag("link_image_choose")) {
            Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(MR.string.profile_card_link_image_choose))
        }
        OutlinedButton(
            onClick = { onThumb(LinkThumbEdit.FromPage) },
            enabled = canUsePage && thumb != LinkThumbEdit.FromPage,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.testTag("link_image_page"),
        ) {
            Icon(Icons.Outlined.Web, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(MR.string.profile_card_link_image_page))
        }
        if (thumb is LinkThumbEdit.Picked || thumb == LinkThumbEdit.FromPage || (thumb == null && hasThumb)) {
            TextButton(onClick = { onThumb(LinkThumbEdit.Removed) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.testTag("link_image_remove")) {
                Text(stringResource(MR.string.profile_card_link_image_remove))
            }
        }
    }
}

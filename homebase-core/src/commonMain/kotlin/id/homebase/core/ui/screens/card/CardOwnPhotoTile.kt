package id.homebase.core.ui.screens.card

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.resources.MR
import id.homebase.resources.profile_card_own_photo
import id.homebase.resources.profile_card_own_photo_options
import id.homebase.resources.profile_card_own_photo_remove
import id.homebase.resources.profile_card_own_photo_replace
import id.homebase.resources.profile_card_own_photo_upload
import id.homebase.resources.profile_card_own_photo_uploading
import org.jetbrains.compose.resources.stringResource

/** The card's own photo as the editor shows it; [onUpload] picks, crops and uploads a new one. */
internal class OwnPhotoUi(
    val uploaded: Boolean,
    val image: HomebaseImageData?,
    val uploading: Boolean,
    val onUpload: (OwnPhotoUse) -> Unit,
    val onRemove: () -> Unit,
)

/** Uploads a photo when there is none; once there is, a tap picks it and a long press, or a tap on it picked, offers Replace and Remove. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OwnPhotoTile(own: OwnPhotoUi, selected: Boolean, enabled: Boolean, dim: String?, modifier: Modifier = Modifier, onSelect: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val ring = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    val description = stringResource(
        when {
            own.uploading -> MR.string.profile_card_own_photo_uploading
            own.uploaded -> MR.string.profile_card_own_photo
            else -> MR.string.profile_card_own_photo_upload
        },
    )
    val active = enabled && !own.uploading
    Box(modifier) {
        Box(
            modifier = Modifier
                .size(width = 56.dp, height = BACKGROUND_TILE_HEIGHT)
                .clip(shape)
                .border(if (selected) 2.5.dp else 1.dp, ring, shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .combinedClickable(
                    enabled = active,
                    role = Role.Button,
                    onLongClickLabel = stringResource(MR.string.profile_card_own_photo_options).takeIf { own.uploaded },
                    onLongClick = { menu = true }.takeIf { own.uploaded },
                    onClick = {
                        when {
                            !own.uploaded -> own.onUpload(OwnPhotoUse.BACKGROUND)
                            selected -> menu = true
                            else -> onSelect()
                        }
                    },
                )
                .semantics {
                    contentDescription = description
                    this.selected = selected
                },
            contentAlignment = Alignment.Center,
        ) {
            when {
                own.uploading -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                own.image != null -> {
                    HomebaseImage(imageData = own.image, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = PHOTO_DIM[dim ?: CardBackgrounds.DEFAULT_DIM] ?: 0f)))
                }
                else -> Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        OwnPhotoMenu(own, expanded = menu, onDismiss = { menu = false }, use = OwnPhotoUse.BACKGROUND)
    }
}

@Composable
internal fun OwnPhotoMenu(own: OwnPhotoUi, expanded: Boolean, onDismiss: () -> Unit, use: OwnPhotoUse) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(MR.string.profile_card_own_photo_replace)) },
            onClick = { onDismiss(); own.onUpload(use) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(MR.string.profile_card_own_photo_remove)) },
            onClick = { onDismiss(); own.onRemove() },
        )
    }
}

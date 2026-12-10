package id.homebase.chat.moments

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.resources.MR
import id.homebase.resources.chat_copy_moments_to_photos
import id.homebase.resources.chat_copy_moments_to_photos_desc
import org.jetbrains.compose.resources.stringResource

/** The chat's "Copy moments to Photos" setting. */
@Composable
fun CopyMomentsRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    SettingsRow(
        icon = Icons.Outlined.PhotoLibrary,
        title = stringResource(MR.string.chat_copy_moments_to_photos),
        supportingText = stringResource(MR.string.chat_copy_moments_to_photos_desc),
        action = SettingsRowAction.Toggle(checked = checked, onCheckedChange = onCheckedChange),
        modifier = modifier,
    )
}

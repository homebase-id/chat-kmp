package id.homebase.chat.widget

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import id.homebase.resources.MR
import id.homebase.resources.chat_moments_new
import org.jetbrains.compose.resources.pluralStringResource

@Composable
internal fun MomentsButton(unseenCount: Int, onOpen: () -> Unit) {
    IconButton(onClick = onOpen) {
        BadgedBox(badge = { Badge() }) {
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = pluralStringResource(MR.plurals.chat_moments_new, unseenCount, unseenCount),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

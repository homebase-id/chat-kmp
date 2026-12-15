package id.homebase.chat.widget

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import id.homebase.chat.moments.MomentsStrip
import id.homebase.resources.MR
import id.homebase.resources.chat_moments_strip_new
import id.homebase.resources.moments_label
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MomentsButton(strip: MomentsStrip, onOpen: () -> Unit) {
    val unseen = strip.unseenCount > 0
    val label = if (unseen) {
        pluralStringResource(MR.plurals.chat_moments_strip_new, strip.unseenCount, strip.unseenCount)
    } else {
        stringResource(MR.string.moments_label)
    }
    IconButton(onClick = onOpen) {
        BadgedBox(badge = { if (unseen) Badge() }) {
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = label,
                tint = if (unseen) MaterialTheme.colorScheme.primary else LocalContentColor.current,
            )
        }
    }
}

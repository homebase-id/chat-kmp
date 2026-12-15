package id.homebase.chat.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.chat_moment_sharing
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MomentSendingBubble(
    shape: Shape,
    footer: @Composable (Color) -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentColor = HomebaseTheme.extendedColors.bubbleSentOnSurface
    Surface(modifier, shape = shape, color = HomebaseTheme.extendedColors.bubbleSentSurface, contentColor = contentColor) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(MR.string.chat_moment_sharing), style = MaterialTheme.typography.bodyMedium)
            }
            footer(contentColor.copy(alpha = 0.72f))
        }
    }
}

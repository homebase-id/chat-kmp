package id.homebase.chat.widget

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** One of a viewer's actions along its bottom, icon over label. [busyLabel] while its work runs ("Sharing…"). */
@Immutable
data class ViewerAction(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val busyLabel: String? = null,
    val testTag: String? = null,
    val onClick: () -> Unit,
)

@Composable
internal fun ViewerActionBar(actions: List<ViewerAction>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        actions.forEach { action -> ViewerActionItem(action, Modifier.weight(1f)) }
    }
}

@Composable
private fun ViewerActionItem(action: ViewerAction, modifier: Modifier) {
    val busy = action.busyLabel != null
    val enabled = action.enabled && !busy
    val color = LocalContentColor.current.let { if (enabled || busy) it else it.copy(alpha = 0.38f) }
    CompositionLocalProvider(LocalContentColor provides color) {
        Column(
            modifier
                .clip(MaterialTheme.shapes.medium)
                .clickable(enabled = enabled, role = Role.Button, onClick = action.onClick)
                .then(action.testTag?.let { Modifier.testTag(it) } ?: Modifier)
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = color, strokeWidth = 2.dp)
                } else {
                    Icon(action.icon, contentDescription = null)
                }
            }
            Text(
                action.busyLabel ?: action.label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

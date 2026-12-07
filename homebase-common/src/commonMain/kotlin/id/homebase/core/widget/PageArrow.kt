package id.homebase.core.widget

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** A round button at a pager's side that turns to the page before or after. */
@Composable
fun PageArrow(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(onClick = onClick, modifier = modifier.padding(horizontal = 8.dp)) {
        Icon(imageVector = icon, contentDescription = contentDescription)
    }
}

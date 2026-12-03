package id.homebase.core.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * A slow-work button's label (UI_BEHAVIORS.md §1): [idle], or a spinner before [working] while [busy]. Both are laid
 * out always, so the button keeps its width.
 */
@Composable
fun BusyLabel(busy: Boolean, idle: StringResource, working: StringResource) {
    Box(contentAlignment = Alignment.Center) {
        Text(stringResource(idle), modifier = Modifier.shownIf(!busy))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.shownIf(busy)) {
            if (busy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
            else Spacer(Modifier.size(18.dp))
            Text(stringResource(working))
        }
    }
}

/** A busy icon button's spinner, in the icon's place and size, saying [description] (UI_BEHAVIORS.md §1). */
@Composable
fun BusyIcon(description: StringResource, size: Dp = 24.dp) {
    val said = stringResource(description)
    CircularProgressIndicator(modifier = Modifier.size(size).semantics { contentDescription = said }, strokeWidth = 2.dp)
}

private fun Modifier.shownIf(visible: Boolean) = if (visible) this else alpha(0f).clearAndSetSemantics {}

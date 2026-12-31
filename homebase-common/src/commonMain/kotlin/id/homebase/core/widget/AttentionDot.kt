package id.homebase.core.widget

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.needs_attention
import org.jetbrains.compose.resources.stringResource

/** On a row or an icon that leads to something to fix. */
@Composable
fun AttentionDot(modifier: Modifier = Modifier) {
    val description = stringResource(MR.string.needs_attention)
    Badge(modifier = modifier.size(10.dp).semantics { contentDescription = description })
}

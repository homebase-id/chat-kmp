package id.homebase.core.widget

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.needs_attention
import org.jetbrains.compose.resources.stringResource

/** On a row or an icon that leads to something to fix. */
@Composable
fun AttentionMark(modifier: Modifier = Modifier, size: Dp = 22.dp) = Icon(
    imageVector = Icons.Filled.Error,
    contentDescription = stringResource(MR.string.needs_attention),
    tint = MaterialTheme.colorScheme.error,
    modifier = modifier.size(size),
)

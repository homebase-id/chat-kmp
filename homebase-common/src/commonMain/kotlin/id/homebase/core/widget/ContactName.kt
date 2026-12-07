package id.homebase.core.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.core.contacts.ContactService
import org.koin.compose.koinInject

@Composable
fun ContactName(
    odinId: OdinId,
    knownName: String?,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleMedium,
    fontWeight: FontWeight? = null,
    color: Color = Color.Unspecified,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val displayName = rememberContactName(odinId, knownName)

    Text(
        text = displayName,
        modifier = modifier,
        style = style,
        fontWeight = fontWeight,
        color = color,
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** [knownName] unless it is only the Homebase ID; else the contact's name; else the Homebase ID. */
@Composable
fun rememberContactName(odinId: OdinId, knownName: String? = null): String {
    knownName?.takeIf { it != odinId.domainName }?.let { return it }
    val names by koinInject<ContactService>().names.collectAsStateWithLifecycle()
    return names[odinId] ?: odinId.domainName
}

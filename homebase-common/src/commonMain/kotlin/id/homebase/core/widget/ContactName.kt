package id.homebase.core.widget

import androidx.compose.material3.MaterialTheme
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.common.OdinId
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

/** A [knownName] that is only the Homebase ID still gets looked up. */
@Composable
fun rememberContactName(odinId: OdinId, knownName: String? = null): String {
    var displayName by remember(odinId, knownName) {
        mutableStateOf(knownName ?: odinId.domainName)
    }
    if (knownName == null || knownName == odinId.domainName) {
        val contactInfo = koinInject<ContactInfoGateway>()
        LaunchedEffect(odinId, knownName) {
            val found = try {
                contactInfo.displayName(odinId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, "ContactName") { "no name for $odinId" }
                null
            }
            found?.takeIf { it.isNotBlank() }?.let { displayName = it }
        }
    }
    return displayName
}

package id.homebase.chat.profilecard

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import id.homebase.chat.widget.UnparseableTypedChip
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.uprightAspect
import id.homebase.core.ui.navigation.navSharedListElement
import id.homebase.resources.MR
import id.homebase.resources.chat_profile_card_open
import id.homebase.resources.chat_profile_card_picture
import id.homebase.resources.chat_profile_card_unparseable
import org.jetbrains.compose.resources.stringResource

// The card export's shape, for a picture whose preview carries no size.
const val CARD_ASPECT = 0.6f

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ProfileCardBubble(
    descriptor: ProfileCardDescriptor?,
    picture: HomebaseImageData?,
    /** Null when the card must not open, as in a preview of the message. */
    authorOdinId: String?,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit,
) {
    if (descriptor == null) {
        UnparseableTypedChip(Icons.Outlined.Badge, stringResource(MR.string.chat_profile_card_unparseable), modifier, footer = footer)
        return
    }
    val uriHandler = LocalUriHandler.current
    val openInApp = LocalOpenProfileCard.current
    val aspect = remember(picture) { picture?.uprightAspect() ?: CARD_ASPECT }
    val open = authorOdinId?.let { { openInApp?.invoke(it, descriptor, picture) ?: uriHandler.openUri(profileCardUrl(it)) } }
    Surface(
        modifier = modifier.width(260.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        val openLabel = stringResource(MR.string.chat_profile_card_open)
        Column(Modifier.combinedClickable(onClick = open ?: {}, onClickLabel = openLabel, onLongClick = onLongClick)) {
            if (picture != null) {
                HomebaseImage(
                    imageData = picture,
                    modifier = (if (open != null) Modifier.navSharedListElement(profileCardPictureKey(picture)) else Modifier).fillMaxWidth().aspectRatio(aspect),
                    contentDescription = stringResource(MR.string.chat_profile_card_picture),
                    contentScale = ContentScale.Crop,
                )
            }
            if (open != null) {
                TextButton(onClick = open, modifier = Modifier.padding(horizontal = 4.dp)) {
                    Icon(Icons.Outlined.Badge, contentDescription = null)
                    Text(openLabel, Modifier.padding(start = 8.dp))
                }
            }
            footer()
        }
    }
}

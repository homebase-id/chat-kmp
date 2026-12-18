package id.homebase.chat.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.chat.conversationlist.MessageListContentModel
import id.homebase.chat.moments.MomentThumbnail
import id.homebase.chat.moments.momentHeroKey
import id.homebase.chat.services.messagePayloadImage
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.forGridTile
import id.homebase.core.ui.navigation.navSharedBounds
import id.homebase.resources.MR
import id.homebase.resources.chat_moment_shared
import id.homebase.resources.chat_moment_shared_you
import id.homebase.resources.chat_new_messages
import id.homebase.resources.moments_label
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun MessagesSection(text: String) {
    Box(
        modifier =
            Modifier.fillMaxWidth().padding(top = 16.dp, start = 32.dp, end = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp
        ) {
            Text(
                text = text,
                modifier = Modifier.padding(
                    horizontal = 12.dp,
                    vertical = 6.dp
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun UnreadMessagesSeparator() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp, horizontal = 16.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(MR.string.chat_new_messages),
            modifier = Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
fun MessagesSystemMessage(
    text: String,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Box(
        modifier =
            Modifier.fillMaxWidth().padding(top = 16.dp, start = 32.dp, end = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            modifier = if (onClick != null) Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick) else Modifier,
        ) {
            Row(
                modifier = Modifier.padding(
                    start = if (leading != null) 10.dp else 12.dp,
                    end = if (trailing != null) 4.dp else 12.dp,
                    top = if (trailing != null) 4.dp else 6.dp,
                    bottom = if (trailing != null) 4.dp else 6.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leading?.invoke()
                Text(
                    text = text,
                    modifier = Modifier.weight(1f, fill = false).padding(
                        start = if (leading != null) 6.dp else 0.dp,
                        end = if (trailing != null) 8.dp else 0.dp,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                trailing?.invoke()
            }
        }
    }
}

@Composable
fun MomentStatusLine(line: MessageListContentModel.Moment, onClick: () -> Unit) {
    val count = line.messageIds.size
    MessagesSystemMessage(
        text = if (line.sharedByYou) pluralStringResource(MR.plurals.chat_moment_shared_you, count, count)
        else pluralStringResource(MR.plurals.chat_moment_shared, count, line.sharerName, count),
        onClick = onClick,
        leading = {
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = stringResource(MR.string.moments_label),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
        },
        trailing = if (line.thumbnails.isEmpty()) null else {
            {
                Box(Modifier.navSharedBounds(momentHeroKey(line.messageIds.first()))) {
                    OverlappingStack(line.thumbnails, step = 14.dp) { MomentLineThumbnail(it) }
                }
            }
        },
    )
}

@Composable
private fun MomentLineThumbnail(thumbnail: MomentThumbnail) {
    val shape = MaterialTheme.shapes.small
    val imageData = remember(thumbnail.source.fileId, thumbnail.payload.key, thumbnail.payload.lastModified) {
        messagePayloadImage(thumbnail.source, thumbnail.payload)?.forGridTile()
    }
    Box(
        Modifier
            .size(28.dp)
            .border(1.dp, MaterialTheme.colorScheme.surfaceContainerHigh, shape)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (imageData != null) {
            HomebaseImage(imageData = imageData, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** [items] along a row, each [step] after the one before; the first lies on top unless [lastOnTop]. */
@Composable
internal fun <T> OverlappingStack(items: List<T>, step: Dp, lastOnTop: Boolean = false, item: @Composable (T) -> Unit) {
    Box {
        for (index in if (lastOnTop) items.indices else items.indices.reversed()) {
            Box(Modifier.padding(start = step * index)) { item(items[index]) }
        }
    }
}

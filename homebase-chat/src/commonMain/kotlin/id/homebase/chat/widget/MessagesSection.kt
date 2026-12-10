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
import androidx.compose.ui.unit.dp
import id.homebase.chat.conversationlist.MessageListContentModel
import id.homebase.chat.moments.MomentThumbnail
import id.homebase.chat.moments.momentLineThumbnails
import id.homebase.chat.services.notificationImage
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.forGridTile
import id.homebase.resources.MR
import id.homebase.resources.chat_moment_shared
import id.homebase.resources.chat_moment_shared_you
import id.homebase.resources.chat_new_messages
import id.homebase.resources.moments_label
import kotlinx.collections.immutable.ImmutableMap
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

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
fun MessagesSystemMessage(text: String, onClick: (() -> Unit)? = null) {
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
            Text(
                text = text,
                modifier = Modifier.padding(
                    horizontal = 12.dp,
                    vertical = 6.dp
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun MomentStatusLine(
    line: MessageListContentModel.Moment,
    thumbnails: ImmutableMap<Uuid, MomentThumbnail>,
    onClick: () -> Unit,
) {
    val count = line.messageIds.size
    val shown = remember(line.messageIds, thumbnails) { momentLineThumbnails(line.messageIds, thumbnails) }
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, start = 32.dp, end = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.padding(start = 10.dp, end = if (shown.isEmpty()) 12.dp else 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = stringResource(MR.string.moments_label),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (line.sharedByYou) pluralStringResource(MR.plurals.chat_moment_shared_you, count, count)
                    else pluralStringResource(MR.plurals.chat_moment_shared, count, line.sharerName, count),
                    modifier = Modifier.weight(1f, fill = false).padding(start = 6.dp, end = if (shown.isEmpty()) 0.dp else 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (shown.isNotEmpty()) MomentLineThumbnails(shown)
            }
        }
    }
}

private val MomentThumbnailSize = 28.dp
private val MomentThumbnailStep = 14.dp

@Composable
private fun MomentLineThumbnails(shown: List<MomentThumbnail>) {
    val shape = MaterialTheme.shapes.small
    Box(Modifier.size(width = MomentThumbnailSize + MomentThumbnailStep * (shown.size - 1), height = MomentThumbnailSize)) {
        // Newest first in [shown]: drawn last, so it lies on top.
        for (index in shown.indices.reversed()) {
            val thumbnail = shown[index]
            val imageData = remember(thumbnail.source.fileId, thumbnail.payload.key, thumbnail.payload.lastModified) {
                notificationImage(thumbnail.source, thumbnail.payload)?.forGridTile()
            }
            Box(
                Modifier
                    .padding(start = MomentThumbnailStep * index)
                    .size(MomentThumbnailSize)
                    .border(1.dp, MaterialTheme.colorScheme.surfaceContainerHigh, shape)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                if (imageData != null) {
                    HomebaseImage(
                        imageData = imageData,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        }
    }
}

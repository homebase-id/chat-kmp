package id.homebase.chat.widget

import androidx.compose.foundation.background
import id.homebase.resources.chat_emergency_locate_title
import id.homebase.resources.chat_emergency_locate_label
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.avatars.AvatarOptions
import id.homebase.chat.data.EmergencyLocateNotice
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import id.homebase.core.ui.theme.withEmojiFont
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
fun MessagesSystemMessage(text: String) {
    Box(
        modifier =
            Modifier.fillMaxWidth().padding(top = 16.dp, start = 32.dp, end = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
        ) {
            Text(
                text = text.withEmojiFont(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun MomentStatusLine(line: MessageListContentModel.Moment, onClick: () -> Unit) {
    val count = line.messageIds.size
    val shape = RoundedCornerShape(24.dp)
    Box(Modifier.fillMaxWidth().padding(top = 16.dp, start = 32.dp, end = 32.dp), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .clip(shape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (line.thumbnails.isNotEmpty()) {
                Box(Modifier.navSharedBounds(momentHeroKey(line.messageIds.first()))) {
                    OverlappingStack(line.thumbnails, step = 28.dp) { MomentLineThumbnail(it) }
                }
                Spacer(Modifier.width(10.dp))
            }
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = stringResource(MR.string.moments_label),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = if (line.sharedByYou) pluralStringResource(MR.plurals.chat_moment_shared_you, count, count)
                else pluralStringResource(MR.plurals.chat_moment_shared, count, line.sharerName, count),
                modifier = Modifier.weight(1f, fill = false).padding(start = 6.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MomentLineThumbnail(thumbnail: MomentThumbnail) {
    val imageData = remember(thumbnail.source.fileId, thumbnail.payload.key, thumbnail.payload.lastModified) {
        messagePayloadImage(thumbnail.source, thumbnail.payload)?.forGridTile()
    }
    // The ring, in the chat's own colour, keeps overlapping circles apart.
    Box(
        Modifier
            .size(44.dp)
            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
            .padding(2.dp)
            .clip(CircleShape)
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

@Composable
fun EmergencyLocateNoticeRow(notice: EmergencyLocateNotice) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, start = 16.dp, end = 16.dp),
    ) {
        Row(modifier = Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(modifier = Modifier.clearAndSetSemantics {}) {
                IdentityAvatar(odinId = notice.author, displayName = notice.name, options = AvatarOptions(size = 40.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(MR.string.chat_emergency_locate_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    text = stringResource(MR.string.chat_emergency_locate_title, notice.name).withEmojiFont(),
                    style = MaterialTheme.typography.titleSmall,
                )
                notice.reason?.let { reason ->
                    Row(modifier = Modifier.height(IntrinsicSize.Min).padding(top = 4.dp)) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.outlineVariant),
                        )
                        Text(
                            text = reason.withEmojiFont(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

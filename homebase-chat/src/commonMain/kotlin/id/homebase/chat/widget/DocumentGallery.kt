package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.conversationlist.DecryptedFileKey
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.widget.preview.chatChipPreviewKind
import id.homebase.chat.widget.preview.documentName
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.LocalFileImage
import id.homebase.core.ui.theme.Dimens
import id.homebase.core.util.formatFileSize
import id.homebase.core.widget.VoiceNoteSender
import id.homebase.resources.MR
import id.homebase.resources.chat_message_pdf_preview
import id.homebase.resources.moments_detail_shared_with_more
import kotlinx.collections.immutable.ImmutableMap
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

private const val MAX_DOCUMENTS = 4
private val PAGE_HEIGHT = 120.dp

/** The documents a bubble draws, and those behind its "+N". */
internal data class DocumentSplit(val shown: List<PayloadDescriptor>, val hidden: List<PayloadDescriptor>)

/** Hides only what the document viewer opens: a later file it can't show would be out of reach behind "+N". */
internal fun List<PayloadDescriptor>.splitDocuments(
    opensInViewer: (PayloadDescriptor) -> Boolean = { chatChipPreviewKind(it.contentType, it.documentName(), it.bytesWritten) != null },
): DocumentSplit {
    val hidden = drop(MAX_DOCUMENTS).filter(opensInViewer)
    return DocumentSplit(this - hidden.toSet(), hidden)
}

/**
 * Several attachments with a document among them: photos and videos in their usual grid, then the documents, two
 * first pages to a row. A document with no page to show is a compact file row.
 */
@Composable
internal fun DocumentGallery(
    payloads: List<PayloadDescriptor>,
    decryptedFiles: ImmutableMap<DecryptedFileKey, String>,
    fileId: Uuid,
    driveId: Uuid,
    keyHeader: KeyHeader,
    modifier: Modifier,
    onMediaClick: ((PayloadDescriptor) -> Unit)?,
    onMediaLongPress: ((PayloadDescriptor, Offset) -> Unit)?,
    onMediaSecondaryPress: ((PayloadDescriptor) -> Unit)?,
    onRequestDecryptedFile: ((PayloadDescriptor) -> Unit)?,
    shape: Shape,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    messageId: Uuid,
    downloadingFiles: Set<String>,
    isUploading: Boolean,
    fillWidth: Boolean,
    audioSender: VoiceNoteSender?,
) {
    val (documents, rest) = remember(payloads) { payloads.partition { it.rendersAsDocumentCard() } }
    val (photos, others) = remember(rest) {
        rest.partition { it.isVisualMedia() && it.key != ChatProtocol.PAYLOAD_KEY_LINKS && it.key != ChatProtocol.PAYLOAD_KEY_LOCATION }
    }
    val (shown, hidden) = remember(documents) { documents.splitDocuments() }
    fun localPage(payload: PayloadDescriptor) = decryptedFiles[DecryptedFileKey(fileId, payload.key, firstPage = true)]
    val (pages, rows) = shown.partition { it.previewThumbnail != null || localPage(it) != null }

    @Composable
    fun FileRow(payload: PayloadDescriptor, rowModifier: Modifier) = MediaItem(
        payload = payload,
        fileId = fileId,
        driveId = driveId,
        decryptedFiles = decryptedFiles,
        keyHeader = keyHeader,
        modifier = rowModifier.onCellSecondaryPress(payload, onMediaSecondaryPress),
        shape = RectangleShape,
        onClick = { onMediaClick?.invoke(payload) },
        onLongPress = { onMediaLongPress?.invoke(payload, it) },
        onRequestDecryptedFile = onRequestDecryptedFile?.let { request -> { request(payload) } },
        sharedTransitionScope = sharedTransitionScope,
        animatedVisibilityScope = animatedVisibilityScope,
        isDownloading = downloadingFiles.contains("${messageId}_${payload.key}"),
        messageId = messageId,
        isUploading = isUploading,
        audioSender = audioSender,
    )

    @Composable
    fun More(moreModifier: Modifier, color: Color) = Box(
        modifier = moreModifier.testTag(MORE_DOCUMENTS_TAG).combinedClickable(
            role = Role.Button,
            onLongClick = { onMediaLongPress?.invoke(hidden.first(), Offset.Zero) },
            onClick = { onMediaClick?.invoke(hidden.first()) },
        ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(MR.string.moments_detail_shared_with_more, hidden.size),
            style = MaterialTheme.typography.headlineMedium,
            color = color,
        )
    }

    Column(
        modifier = modifier
            .then(if (fillWidth) Modifier else Modifier.widthIn(max = Dimens.MediaBubble.documentMaxWidth))
            .fillMaxWidth()
            .clip(shape),
        verticalArrangement = Arrangement.spacedBy(GALLERY_CELL_SPACING),
    ) {
        MediaGallery(
            payloads = photos,
            fileId = fileId,
            driveId = driveId,
            keyHeader = keyHeader,
            onMediaClick = onMediaClick,
            onMediaLongPress = onMediaLongPress,
            onMediaSecondaryPress = onMediaSecondaryPress,
            shape = RectangleShape,
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
            messageId = messageId,
            downloadingFiles = downloadingFiles,
            isUploading = isUploading,
            fillWidth = true,
        )
        others.forEach { FileRow(it, Modifier.fillMaxWidth()) }
        pages.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(GALLERY_CELL_SPACING)) {
                pair.forEach { payload ->
                    Column(
                        modifier = Modifier.weight(1f)
                            .onCellSecondaryPress(payload, onMediaSecondaryPress)
                            .combinedClickable(
                                onLongClick = { onMediaLongPress?.invoke(payload, Offset.Zero) },
                                onClick = { onMediaClick?.invoke(payload) },
                            ),
                    ) {
                        Box(Modifier.fillMaxWidth().height(PAGE_HEIGHT)) {
                            FirstPage(payload, localPage(payload), fileId, driveId, keyHeader)
                            if (hidden.isNotEmpty() && payload == pages.last()) {
                                More(
                                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f)),
                                    Color.White,
                                )
                            }
                        }
                        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                            Text(
                                text = payload.documentName(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            payload.bytesWritten?.let {
                                Text(
                                    text = it.formatFileSize(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        rows.forEach { payload ->
            if (hidden.isNotEmpty() && pages.isEmpty() && payload == rows.last()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FileRow(payload, Modifier.weight(1f))
                    More(Modifier.size(72.dp), MaterialTheme.colorScheme.onSurface)
                }
            } else {
                FileRow(payload, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun FirstPage(payload: PayloadDescriptor, localPage: String?, fileId: Uuid, driveId: Uuid, keyHeader: KeyHeader) {
    val description = stringResource(MR.string.chat_message_pdf_preview)
    val imageData = rememberDocumentPage(payload, fileId, driveId, keyHeader)
    if (imageData != null) {
        HomebaseImage(
            imageData = imageData,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
            contentDescription = description,
        )
    } else if (localPage != null) {
        LocalFileImage(localPage, description, Modifier.fillMaxSize(), ContentScale.Crop, Alignment.TopCenter)
    }
}

internal const val MORE_DOCUMENTS_TAG = "moreDocuments"

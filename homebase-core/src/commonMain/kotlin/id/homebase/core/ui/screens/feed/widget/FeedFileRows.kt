package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.widget.DocumentMediaItem
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.mediaSource
import id.homebase.core.image.HomebaseImageData

internal fun PayloadDescriptor.isFeedFile(): Boolean = !isVisualMedia() && !isAudio()

internal fun PayloadDescriptor.feedFileName(): String =
    filename() ?: appContent()?.takeIf { it.isNotBlank() } ?: key

@Composable
internal fun FeedFileRows(
    post: FeedPostItem,
    files: List<PayloadDescriptor>,
    onFileClick: (PayloadDescriptor) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        files.forEach { payload ->
            key(payload.key) {
                val source = post.mediaSource()
                val previewImageData = remember(post.fileId, source, payload) {
                    if (payload.thumbnails.isNullOrEmpty() && payload.previewThumbnail == null) {
                        null
                    } else {
                        HomebaseImageData.from(
                            driveId = source.driveId,
                            fileId = post.fileId,
                            descriptor = payload,
                            keyHeader = payload.iv?.let { KeyHeader(iv = it.bytes, aesKey = post.keyHeader.aesKey) }
                                ?: KeyHeader.empty(),
                            isEncrypted = post.isEncrypted,
                            peer = source.peer,
                        )
                    }
                }
                DocumentMediaItem(
                    payload = payload,
                    onDownloadClick = { onFileClick(payload) },
                    onLongPress = {},
                    previewImageData = previewImageData,
                    showDownloadButton = false,
                )
            }
        }
    }
}

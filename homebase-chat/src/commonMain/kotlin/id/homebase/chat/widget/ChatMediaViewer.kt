package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import id.homebase.chat.data.MessageUiModel
import id.homebase.core.clipboard.canCopyImageToClipboard
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.conversationlist.ConversationListUiAction.CloseFullScreenOverlay
import id.homebase.chat.conversationlist.ConversationListUiAction.DeleteMessage
import id.homebase.chat.conversationlist.ConversationListUiAction.DownloadMedia
import id.homebase.chat.conversationlist.ConversationListUiAction.DownloadVideoMedia
import id.homebase.chat.conversationlist.ConversationListUiAction.ShareMedia
import id.homebase.chat.conversationlist.DecryptedFileKey
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.conversationlist.messageById
import id.homebase.chat.data.isImage
import id.homebase.core.util.getUriHandler
import id.homebase.core.widget.quickReactions
import id.homebase.chat.viewonce.ViewOnceViewer

/**
 * Rendered either inside the messages pane (single-pane, where the shared-element scopes come
 * from the pane's own AnimatedContent) or lifted above the list/detail scaffold (two-pane, where
 * there is no bubble to pair with and the scopes only drive a fade).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatMediaViewer(
    data: FullScreenOverlay.MediaViewer,
    uiState: MessageListUiState,
    vaultActive: Boolean,
    onUiAction: (ConversationListUiAction) -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    // The forward sheet opens in the conversation, so the viewer closes first, as Reply does.
    fun forward(message: MessageUiModel?): (() -> Unit)? = message?.takeIf { it.actionPolicy.allowForward && !it.isDeleted }?.let {
        {
            onUiAction(CloseFullScreenOverlay)
            onUiAction(ConversationListUiAction.ForwardMessage(it))
        }
    }
    when (data) {
        is FullScreenOverlay.ViewMessageData -> {
            val viewed = uiState.messageById(data.messageId)
            val downloading = uiState.downloadingFiles
            FullScreenMediaViewer(
                data = data,
                uncropsTile = true,
                isDownloading = { key -> "${data.messageId}_$key" in downloading || "${data.fileId}_$key" in downloading },
                uploadStatus = if (data.payloads.any { it.isVideo() }) uiState.uploadProgress[data.messageId] else null,
                onShare = { id, key -> onUiAction(ShareMedia(id, key)) },
                onSave = { message, key -> onUiAction(DownloadMedia(message, key)) },
                // Needs no loaded message: a reply can open one from long ago.
                onSaveVideo = { onUiAction(DownloadVideoMedia(it.fileId, it.payloadKey, it.keyHeader, it.payload)) },
                onSaveSticker = { message, key ->
                    onUiAction(ConversationListUiAction.SaveStickerFromMessage(message, key))
                },
                onSaveToVault = if (vaultActive) { id, key ->
                    onUiAction(ConversationListUiAction.SaveMediaToVault(id, key))
                } else null,
                onCopyImage = if (data.canCopyImage()) { id, key ->
                    onUiAction(ConversationListUiAction.CopyImage(id, key))
                } else null,
                onDelete = viewed?.takeIf { !it.isDeleted }?.let { { id -> onUiAction(DeleteMessage(id)) } },
                onReply = viewed?.takeIf { it.actionPolicy.allowReply && !it.isDeleted }?.let { target ->
                    { _, key ->
                        onUiAction(ConversationListUiAction.ReplyToMessage(target, key))
                        onUiAction(CloseFullScreenOverlay)
                    }
                },
                onForward = forward(viewed),
                canShareVideo = { key -> viewed?.payloads?.find { it.key == key }?.iv != null },
                onDismiss = { onUiAction(CloseFullScreenOverlay) },
                animatedVisibilityScope = animatedVisibilityScope,
                sharedTransitionScope = sharedTransitionScope,
            )
        }

        is FullScreenOverlay.VideoPlayerData -> {
            val viewed = data.messageId?.let { uiState.messageById(it) }?.takeIf { !it.isDeleted }
            FullScreenVideoPlayer(
                data = data,
                isDownloading = "${data.fileId}_${data.payloadKey}" in uiState.downloadingFiles,
                onDismiss = { onUiAction(CloseFullScreenOverlay) },
                onSave = {
                    onUiAction(
                        DownloadVideoMedia(data.fileId, data.payloadKey, data.keyHeader, data.payload)
                    )
                },
                uploadStatus = data.uploadMessageId?.let { uiState.uploadProgress[it] },
                // Only once uploaded: sharing reads the drive's copy.
                onShare = viewed?.takeIf { m -> m.payloads?.find { it.key == data.payloadKey }?.iv != null }
                    ?.let { { onUiAction(ShareMedia(it.id, data.payloadKey)) } },
                onForward = forward(viewed),
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
            )
        }

        is FullScreenOverlay.ViewOnceViewer -> ViewOnceViewer(
            data = data,
            onViewerClosed = {
                onUiAction(ConversationListUiAction.ViewOnceViewerClosed(data.conversationId, data.messageId))
            },
            onScreenshot = {
                onUiAction(ConversationListUiAction.ViewOnceScreenshot(data.conversationId, data.messageId))
            },
            reactions = remember(uiState.userDefaultReactions) { quickReactions(uiState.userDefaultReactions) },
            onReact = { emoji ->
                onUiAction(ConversationListUiAction.ViewOnceReact(data.conversationId, data.messageId, emoji))
            },
            onReply = { onUiAction(ConversationListUiAction.ViewOnceReply(data.messageId)) },
            onDismiss = { onUiAction(CloseFullScreenOverlay) },
        )

        // One opened while another still fades out would take over its page.
        is FullScreenOverlay.FilePreviewData -> key(data.messageId, data.payloadKey) {
            val viewed = uiState.messageById(data.messageId)?.takeIf { !it.isDeleted }
            val sharesFiles = getUriHandler().sharesFiles
            ChatFilePreview(
                data = data,
                filePath = { key -> uiState.decryptedFiles[DecryptedFileKey(data.fileId, key)] },
                isDownloading = { key -> "${data.messageId}_$key" in uiState.downloadingFiles },
                onDownload = { key -> onUiAction(DownloadMedia(data.messageId, key)) },
                // Without an IV it isn't uploaded yet, and sharing one that failed to load would only fail again.
                canShare = { key -> sharesFiles && key !in data.failedKeys && viewed?.payloads?.find { it.key == key }?.iv != null },
                isSharing = { key -> "${data.messageId}_$key" in uiState.sharingFiles },
                onShare = { key -> onUiAction(ShareMedia(data.messageId, key)) },
                onForward = forward(viewed),
                onReached = { key -> onUiAction(ConversationListUiAction.FilePreviewReached(data.messageId, key)) },
                onDismiss = { onUiAction(CloseFullScreenOverlay) },
                animatedVisibilityScope = animatedVisibilityScope,
            )
        }
    }
}

/** Offered from the viewer's own payloads, so it holds for a message outside the loaded page. */
internal fun FullScreenOverlay.ViewMessageData.canCopyImage(): Boolean =
    canCopyImageToClipboard && payloads.any { it.iv != null && it.isImage }

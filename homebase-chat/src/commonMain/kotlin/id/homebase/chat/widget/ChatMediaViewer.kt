package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
    when (data) {
        is FullScreenOverlay.ViewMessageData -> {
            val viewed = uiState.messageById(data.messageId)
            val forwarded = viewed?.takeIf { it.actionPolicy.allowForward && !it.isDeleted }
            FullScreenMediaViewer(
                data = data,
                uncropsTile = true,
                isDownloading = { key -> "${data.messageId}_$key" in uiState.downloadingFiles },
                uploadStatus = uiState.uploadProgress[data.messageId],
                onShare = { id, key -> onUiAction(ShareMedia(id, key)) },
                onSave = { message, key -> onUiAction(DownloadMedia(message, key)) },
                onSaveSticker = { message, key ->
                    onUiAction(ConversationListUiAction.SaveStickerFromMessage(message, key))
                },
                onSaveToVault = if (vaultActive) { id, key ->
                    onUiAction(ConversationListUiAction.SaveMediaToVault(id, key))
                } else null,
                onCopyImage = if (data.canCopyImage()) { id, key ->
                    onUiAction(ConversationListUiAction.CopyImage(id, key))
                } else null,
                onDelete = { onUiAction(DeleteMessage(it)) },
                onReply = viewed?.takeIf { it.actionPolicy.allowReply && !it.isDeleted }?.let { target ->
                    { _, key ->
                        onUiAction(ConversationListUiAction.ReplyToMessage(target, key))
                        onUiAction(CloseFullScreenOverlay)
                    }
                },
                // The forward sheet opens in the conversation, so the viewer closes first, as Reply does.
                onForward = forwarded?.let { message ->
                    {
                        onUiAction(CloseFullScreenOverlay)
                        onUiAction(ConversationListUiAction.ForwardMessage(message))
                    }
                },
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
                // The forward sheet opens in the conversation, so the viewer closes first, as Reply does.
                onForward = viewed?.takeIf { it.actionPolicy.allowForward }?.let { message ->
                    {
                        onUiAction(CloseFullScreenOverlay)
                        onUiAction(ConversationListUiAction.ForwardMessage(message))
                    }
                },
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

        is FullScreenOverlay.FilePreviewData -> ChatFilePreview(
            title = data.title,
            kind = data.kind,
            userDate = data.userDate,
            filePath = uiState.decryptedFiles[DecryptedFileKey(data.fileId, data.payloadKey)],
            isDownloading = "${data.messageId}_${data.payloadKey}" in uiState.downloadingFiles,
            onDownload = { onUiAction(DownloadMedia(data.messageId, data.payloadKey)) },
            onDismiss = { onUiAction(CloseFullScreenOverlay) },
        )
    }
}

/** Offered from the viewer's own payloads, so it holds for a message outside the loaded page. */
internal fun FullScreenOverlay.ViewMessageData.canCopyImage(): Boolean =
    canCopyImageToClipboard && payloads.any { it.iv != null && it.isImage }

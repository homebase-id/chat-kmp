package id.homebase.chat.conversationlist

import id.homebase.api.file.contentTypeFromBytes
import co.touchlab.kermit.Logger
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.scratchDir
import id.homebase.api.lib.image.ImageFormatDetector
import id.homebase.api.video.VideoCompressionService
import id.homebase.api.video.VideoThumbnailService
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowInfoMessage
import id.homebase.core.audio.AudioFileInfo
import id.homebase.core.audio.AudioRecorder
import id.homebase.core.audio.AudioWaveFormGenerator
import id.homebase.core.audio.MicrophoneBlockedException
import id.homebase.core.audio.NoMicrophoneException
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.api.file.contentType
import id.homebase.api.file.fileSuffixFromBytes
import id.homebase.chat.services.image.StickerImageProcessor
import id.homebase.chat.services.image.removeBackground
import id.homebase.chat.services.image.warmUpBackgroundRemoval
import id.homebase.imageeditor.ui.CropResultBus
import id.homebase.imageeditor.ui.DrawResultBus
import id.homebase.resources.MR
import id.homebase.resources.chat_attach_file_failed
import id.homebase.resources.chat_error_apply_crop
import id.homebase.resources.chat_error_apply_drawing
import id.homebase.resources.chat_error_cannot_crop
import id.homebase.resources.chat_error_send_file_editor_open
import id.homebase.resources.chat_error_cannot_draw
import id.homebase.resources.chat_error_open_cropper
import id.homebase.resources.chat_error_open_draw_editor
import id.homebase.resources.chat_error_paste_image
import id.homebase.resources.chat_error_microphone_blocked
import id.homebase.resources.chat_error_no_microphone
import id.homebase.resources.chat_error_send_recording
import id.homebase.resources.chat_error_start_recording
import id.homebase.resources.chat_error_unattach_file
import id.homebase.resources.chat_message_audio_recording_help
import id.homebase.resources.chat_remove_background_failed
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CancellationException
import id.homebase.core.util.isWeb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid
import id.homebase.core.files.materializeForUpload

/**
 * Handles attachment-editor and audio-recording action arms (attach / unattach
 * platform files, gallery items, clipboard images; crop / draw / trim editors;
 * record / stop / cancel audio) extracted from `ConversationListViewModel.onAction`.
 *
 * Owns the in-flight `pendingThumbnails` map for video poster extraction so the
 * editor can open instantly (Signal-style) while FFmpeg / MediaMetadataRetriever
 * runs in the background. The send path (still in the VM, via
 * `addMessageWithFiles`) calls back into [ensureThumbnail] so the message envelope
 * still ships a poster frame.
 *
 * Behavior is byte-identical to the previous in-VM implementation; the move is
 * purely structural — see PR 4 in `lucky-chasing-valley.md` for context.
 */
internal class AttachmentHandler(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ConversationListUiState>,
    private val messagesUiState: MutableStateFlow<MessageListUiState>,
    private val fileOperationsProvider: FileOperationsProvider,
    private val cropResultBus: CropResultBus,
    private val drawResultBus: DrawResultBus,
    private val audioRecorder: AudioRecorder,
    private val audioWaveFormGenerator: AudioWaveFormGenerator,
    private val sendEvent: (ConversationListUiEvent) -> Unit,
    private val dispatch: (ConversationListUiAction) -> Unit,
    private val addMessageWithFiles: (conversationId: Uuid, content: String, files: List<AttachmentPendingFile>) -> Unit,
    private val sendSticker: (conversationId: Uuid, bytes: ByteArray, contentType: String) -> Unit,
) {

    // Tracks in-flight video thumbnail extraction per pending attachment so the editor can
    // open instantly (Signal-style) while the FFmpeg/MediaMetadataRetriever poster work
    // happens in the background. The send path awaits these so the message envelope still
    // ships a poster frame.
    private val pendingThumbnails = mutableMapOf<Uuid, Deferred<ByteArray?>>()

    internal fun extractThumbnailAsync(attachmentId: Uuid, videoPath: String) {
        val deferred = scope.async {
            runCatching { VideoThumbnailService.extractPosterFrame(videoPath) }.getOrNull()
        }
        pendingThumbnails[attachmentId] = deferred
        // Duration is needed by the trim screen and is cheap to read; kick it off in
        // parallel with the poster extraction.
        val durationDeferred = scope.async {
            runCatching { id.homebase.api.video.VideoCompressionService.getDurationMs(videoPath) }
                .getOrNull()
        }
        // Patched separately: the editor's player waits on the duration, which lands long before a decoded poster.
        scope.launch {
            val durationMs = try {
                durationDeferred.await()
            } catch (_: CancellationException) {
                null
            }?.takeIf { it > 0 } ?: return@launch
            // videoPath is the path the extractor was handed; the duration-gated filmstrip and player both play it.
            patchPendingVideo(attachmentId) { it.copy(durationMs = durationMs, playablePath = videoPath) }
        }
        scope.launch {
            val bytes = try {
                deferred.await()
            } catch (_: CancellationException) {
                null
            }
            pendingThumbnails.remove(attachmentId)
            if (bytes != null) patchPendingVideo(attachmentId) { it.copy(thumbnailBytes = bytes, playablePath = videoPath) }
        }
    }

    private fun patchPendingVideo(
        attachmentId: Uuid,
        patch: (AttachmentPendingFile.FileVideo) -> AttachmentPendingFile.FileVideo,
    ) {
        messagesUiState.update { state ->
            val overlay = state.fullScreenOverlay as? FullScreenOverlay.AttachmentData ?: return@update state
            if (overlay.attachments.none { it.attachmentId == attachmentId }) return@update state
            val updated = overlay.attachments.map { a ->
                if (a is AttachmentPendingFile.FileVideo && a.attachmentId == attachmentId) patch(a) else a
            }
            state.copy(fullScreenOverlay = overlay.copy(attachments = updated))
        }
    }

    internal suspend fun ensureThumbnail(file: AttachmentPendingFile.FileVideo): AttachmentPendingFile.FileVideo {
        if (file.thumbnailBytes != null) return file
        val pending = pendingThumbnails.remove(file.attachmentId) ?: return file
        val bytes = runCatching { pending.await() }.getOrNull()
        return if (bytes != null) file.copy(thumbnailBytes = bytes) else file
    }

    fun handleAttachPlatformFile(action: ConversationListUiAction.AttachPlatformFile) {
        scope.launch {
            try {
                val newFiles = action.files.map { picked ->
                    // Read the type off the PICKED handle first — the copy below is a plain file
                    // whose extension-less photo-picker name resolves to octet-stream (#1149).
                    val ct = picked.contentType()
                    // Copy the picked file into the sandbox NOW, while the picker's iOS
                    // security scope is still live. The send path later reads the file by
                    // path from a separate coroutine, where a path-rebuilt NSURL has no
                    // scope — so without this copy `readFileData` throws "Unable to read
                    // file". No-op on web; a cheap sandbox copy elsewhere. See
                    // AttachmentUploadResolve.materializeForUpload.
                    val it = picked.materializeForUpload(fileOperationsProvider)
                    when {
                        VideoCompressionService.canRead(ct) -> AttachmentPendingFile.FileVideo(
                            Uuid.generateV7(),
                            it,
                            thumbnailBytes = null,
                            sourceContentType = ct,
                        )

                        action.isImage || ct.startsWith("image/") -> AttachmentPendingFile.FileImage(
                            Uuid.generateV7(),
                            it,
                            sourceContentType = ct,
                        )

                        else -> AttachmentPendingFile.File(
                            Uuid.generateV7(),
                            it,
                            sourceContentType = ct,
                        )
                    }
                }
                if (newFiles.isEmpty()) return@launch
                val newOverlay = editorWith(action.conversationId, newFiles) ?: return@launch

                messagesUiState.update {
                    it.copy(
                        fullScreenOverlay = newOverlay,
                    )
                }

                // Image editor is open — pre-warm the background-removal model so the
                // first "Remove background" tap is usually instant (Android-only; no-op
                // elsewhere and when no image was attached).
                maybeWarmUpBackgroundRemoval(newFiles)

                // Editor is now visible — extract thumbnails in the background and
                // patch the pending FileVideo entries when they complete.
                newFiles.forEach { f ->
                    if (f is AttachmentPendingFile.FileVideo) {
                        // Hand the extractor/editor a cheap playable handle: a blob: object URL on
                        // web (O(1), no whole-file read, no base64) or the real path on native.
                        // The okio materialization for upload happens later at send time
                        // (MessageActionsHandler.toUploadPath), not here.
                        extractThumbnailAsync(f.attachmentId, f.file.toPlayableUrl())
                    }
                }
            } catch (e: Exception) {
                Logger.e("Failed to attach file(s)", e)
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_attach_file_failed,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    fun handleAttachGalleryItem(action: ConversationListUiAction.AttachGalleryItem) {
        scope.launch {
            try {
                val newFiles = action.files.map {
                    if (it.mimeType.startsWith("video/")) {
                        AttachmentPendingFile.FileVideo(
                            Uuid.generateV7(),
                            it.file,
                            // The gallery PlatformFile path is a bare PHAsset localIdentifier on iOS
                            // (no extension), so carry the real filename for content-type resolution.
                            sourceFileName = it.fileName,
                            thumbnailBytes = null,
                        )
                    } else {
                        AttachmentPendingFile.Gallery(Uuid.generateV7(), it)
                    }
                }
                val conversation = uiState.value.activeConversations.find {
                    it.conversation.id == action.conversationId
                }
                if (newFiles.isEmpty() || conversation == null) return@launch

                val overlay = messagesUiState.value.fullScreenOverlay
                val newOverlay = if (overlay is FullScreenOverlay.AttachmentData) {
                    overlay.copy(
                        attachments = overlay.attachments + newFiles,
                    )
                } else {
                    FullScreenOverlay.AttachmentData(
                        conversationTitle = conversation.getDisplayName(),
                        conversationId = action.conversationId,
                        selected = newFiles.last().attachmentId,
                        attachments = newFiles,
                    )
                }

                messagesUiState.update {
                    it.copy(
                        fullScreenOverlay = newOverlay,
                    )
                }

                // Image editor is open — pre-warm the background-removal model (no-op
                // when no image was attached or the platform is unsupported).
                maybeWarmUpBackgroundRemoval(newFiles)

                // Editor visible — kick off thumbnail extraction in parallel.
                newFiles.zip(action.files).forEach { (pending, gallery) ->
                    if (pending is AttachmentPendingFile.FileVideo) {
                        // Cheap playable handle (blob: URL on web, real path on native); see
                        // handleAttachPlatformFile. Send-time materialization is separate.
                        val rawPath = gallery.file.toPlayableUrl()
                        // iOS quick-switch hands a bare PHAsset localIdentifier (photoLibraryAssetId)
                        // that AVPlayer (the editor preview) and the thumbnail/duration probe can't
                        // open — materialize it to a real temp file first. Android content:// and
                        // desktop paths are playable as-is; send resolves `file` separately either way.
                        val playable = if (fileOperationsProvider.isPhotoLibraryAsset(rawPath)) {
                            fileOperationsProvider.resolveToFilePath(rawPath)
                        } else {
                            rawPath
                        }
                        extractThumbnailAsync(pending.attachmentId, playable)
                    }
                }
            } catch (e: Exception) {
                Logger.e("Failed to attach file(s)", e)
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_attach_file_failed,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    fun handleUnAttachFile(action: ConversationListUiAction.UnAttachFile) {
        scope.launch {
            try {
                val fullScreenOverlay = messagesUiState.value.fullScreenOverlay
                if (fullScreenOverlay == null || fullScreenOverlay !is FullScreenOverlay.AttachmentData) return@launch

                val newFiles = fullScreenOverlay.attachments.filter {
                    it.attachmentId != action.id
                }
                messagesUiState.update {
                    it.copy(
                        fullScreenOverlay = if (newFiles.isEmpty()) null else fullScreenOverlay.copy(attachments = newFiles),
                    )
                }
                // Release the removed video's playable handle (web blob: URL; no-op on native).
                fullScreenOverlay.attachments
                    .filter { it.attachmentId == action.id }
                    .forEach { if (it is AttachmentPendingFile.FileVideo) it.playablePath?.let(::revokePlayableUrl) }
            } catch (e: Exception) {
                Logger.e("Failed to unattach file", e)
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_unattach_file,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    private fun editorWith(
        conversationId: Uuid,
        newFiles: List<AttachmentPendingFile>,
    ): FullScreenOverlay.AttachmentData? {
        val chatListCapture = conversationId == NO_CONVERSATION
        val conversation = uiState.value.activeConversations.find { it.conversation.id == conversationId }
        if (conversation == null && !chatListCapture) return null
        val overlay = messagesUiState.value.fullScreenOverlay as? FullScreenOverlay.AttachmentData
        if (overlay != null && overlay.isChatListCapture != chatListCapture) {
            if (chatListCapture) sendEvent(ShowErrorMessage(MR.string.chat_error_send_file_editor_open, overlay.conversationTitle))
            return null
        }
        return overlay?.copy(attachments = overlay.attachments + newFiles)
            ?: FullScreenOverlay.AttachmentData(
                conversationTitle = conversation?.getDisplayName().orEmpty(),
                conversationId = conversationId,
                selected = newFiles.last().attachmentId,
                attachments = newFiles,
            )
    }

    fun handleAttachClipboardImage(action: ConversationListUiAction.AttachClipboardImage) {
        val bytes = action.imageBytes
        // The sticker-or-GIF prompt lives in the open chat; a chat-list capture has none, so it stays a GIF.
        if (action.conversationId != NO_CONVERSATION && ImageFormatDetector.isAnimatedGif(bytes)) {
            messagesUiState.update { it.copy(pendingGifPaste = PendingGifPaste(action.conversationId, bytes)) }
            return
        }
        stageClipboardImage(action.conversationId, bytes)
    }

    fun handleSendPastedGifAsSticker() {
        val paste = takePendingGifPaste() ?: return
        sendSticker(paste.conversationId, paste.bytes, "image/gif")
    }

    fun handleSendPastedGifAsGif() {
        val paste = takePendingGifPaste() ?: return
        stageClipboardImage(paste.conversationId, paste.bytes)
    }

    fun handleDismissPastedGif() {
        takePendingGifPaste()
    }

    private fun takePendingGifPaste(): PendingGifPaste? =
        messagesUiState.getAndUpdate { it.copy(pendingGifPaste = null) }.pendingGifPaste

    private fun stageClipboardImage(conversationId: Uuid, imageBytes: ByteArray) {
        scope.launch {
            try {
                // The temp file's EXTENSION is what the send path turns into the wire
                // content-type: MessageActionsHandler resolves it via resolveContentType(
                // fileName = file.name, ...), which falls back to extension-based lookup
                // for a bare temp file with no rich platform MIME. So a pasted animated
                // GIF written to a ".png" file would ship as image/gif's bytes mislabeled
                // image/png — the receiver would request a thumbnail (image/gif is in
                // THUMBLESS_CONTENT_TYPES, image/png isn't) and the GIF would not animate.
                // Sniff the magic bytes and pick the matching extension so the bytes and
                // their declared type agree end to end. We never re-encode the bytes.
                val suffix = clipboardImageSuffix(imageBytes)
                val tempPath = fileOperationsProvider.writeBytesToTempFile(
                    imageBytes,
                    "clipboard_image",
                    suffix
                )
                val platformFile = platformFileFromPath(tempPath)
                val newFile = AttachmentPendingFile.FileImage(
                    Uuid.generateV7(),
                    platformFile
                )
                val newOverlay = editorWith(conversationId, listOf(newFile)) ?: return@launch

                messagesUiState.update {
                    it.copy(fullScreenOverlay = newOverlay)
                }

                // A pasted image is always image-like — pre-warm the background-removal model.
                maybeWarmUpBackgroundRemoval(listOf(newFile))
            } catch (e: Exception) {
                Logger.e("Failed to attach clipboard image", e)
                sendEvent(ShowErrorMessage(MR.string.chat_error_paste_image, e.message ?: ""))
            }
        }
    }

    /* Crop attachment */
    fun handleRequestCropAttachment(action: ConversationListUiAction.RequestCropAttachment) {
        scope.launch {
            try {
                val overlay = messagesUiState.value.fullScreenOverlay as? FullScreenOverlay.AttachmentData
                val attachment = overlay?.attachments?.firstOrNull {
                    it.attachmentId == action.attachmentId
                }
                val sourcePath = when (attachment) {
                    is AttachmentPendingFile.FileImage -> attachment.file.toString()
                    is AttachmentPendingFile.Gallery -> attachment.image.file.toString()
                    else -> null
                }
                if (sourcePath == null) {
                    sendEvent(ShowErrorMessage(MR.string.chat_error_cannot_crop))
                    return@launch
                }
                val bytes = fileOperationsProvider.readFileBytes(sourcePath)
                val requestId = Uuid.random()
                cropResultBus.postSource(requestId, bytes)

                scope.launch {
                    cropResultBus.resultsFor(requestId).collect { result ->
                        dispatch(
                            ConversationListUiAction.ApplyCropResult(
                                action.conversationId,
                                action.attachmentId,
                                result.bytes,
                            )
                        )
                    }
                }

                sendEvent(ConversationListUiEvent.NavigateToCropper(requestId))
            } catch (e: Exception) {
                Logger.e("RequestCropAttachment failed", e)
                sendEvent(ShowErrorMessage(MR.string.chat_error_open_cropper, e.message ?: ""))
            }
        }
    }

    fun handleApplyCropResult(action: ConversationListUiAction.ApplyCropResult) {
        scope.launch {
            try {
                val tempPath = fileOperationsProvider.writeBytesToTempFile(
                    action.croppedBytes,
                    "cropped_image",
                    fileSuffixFromBytes(action.croppedBytes),
                )
                val overlay = messagesUiState.value.fullScreenOverlay
                if (overlay !is FullScreenOverlay.AttachmentData) return@launch
                val newAttachments = overlay.attachments.map { existing ->
                    if (existing.attachmentId == action.attachmentId) existing.editedTo(tempPath) else existing
                }
                messagesUiState.update {
                    it.copy(fullScreenOverlay = overlay.copy(attachments = newAttachments))
                }
            } catch (e: Exception) {
                Logger.e("ApplyCropResult failed", e)
                sendEvent(ShowErrorMessage(MR.string.chat_error_apply_crop, e.message ?: ""))
            }
        }
    }

    private fun AttachmentPendingFile.editedTo(tempPath: String) = AttachmentPendingFile.FileImage(
        id = attachmentId,
        file = id.homebase.core.clipboard.platformFileFromPath(tempPath),
        forceSticker = when (this) {
            is AttachmentPendingFile.FileImage -> forceSticker
            is AttachmentPendingFile.Gallery -> forceSticker
            else -> false
        },
    )

    /* Draw on attachment — same shape as crop, different result bus. */
    fun handleRequestDrawAttachment(action: ConversationListUiAction.RequestDrawAttachment) {
        scope.launch {
            try {
                val overlay = messagesUiState.value.fullScreenOverlay as? FullScreenOverlay.AttachmentData
                val attachment = overlay?.attachments?.firstOrNull {
                    it.attachmentId == action.attachmentId
                }
                val sourcePath = when (attachment) {
                    is AttachmentPendingFile.FileImage -> attachment.file.toString()
                    is AttachmentPendingFile.Gallery -> attachment.image.file.toString()
                    else -> null
                }
                if (sourcePath == null) {
                    sendEvent(ShowErrorMessage(MR.string.chat_error_cannot_draw))
                    return@launch
                }
                val bytes = fileOperationsProvider.readFileBytes(sourcePath)
                val requestId = Uuid.random()
                drawResultBus.postSource(requestId, bytes)

                scope.launch {
                    drawResultBus.resultsFor(requestId).collect { result ->
                        dispatch(
                            ConversationListUiAction.ApplyDrawResult(
                                action.conversationId,
                                action.attachmentId,
                                result.bytes,
                            )
                        )
                    }
                }

                sendEvent(ConversationListUiEvent.NavigateToDrawer(requestId))
            } catch (e: Exception) {
                Logger.e("RequestDrawAttachment failed", e)
                sendEvent(ShowErrorMessage(MR.string.chat_error_open_draw_editor, e.message ?: ""))
            }
        }
    }

    fun handleApplyDrawResult(action: ConversationListUiAction.ApplyDrawResult) {
        scope.launch {
            try {
                val tempPath = fileOperationsProvider.writeBytesToTempFile(
                    action.paintedBytes,
                    "painted_image",
                    fileSuffixFromBytes(action.paintedBytes),
                )
                val overlay = messagesUiState.value.fullScreenOverlay
                if (overlay !is FullScreenOverlay.AttachmentData) return@launch
                val newAttachments = overlay.attachments.map { existing ->
                    if (existing.attachmentId == action.attachmentId) existing.editedTo(tempPath) else existing
                }
                messagesUiState.update {
                    it.copy(fullScreenOverlay = overlay.copy(attachments = newAttachments))
                }
            } catch (e: Exception) {
                Logger.e("ApplyDrawResult failed", e)
                sendEvent(ShowErrorMessage(MR.string.chat_error_apply_drawing, e.message ?: ""))
            }
        }
    }

    /**
     * Best-effort: when an image editor opens on a device that supports background
     * removal, ask the platform to pre-download the segmentation model (Android's ML
     * Kit optional module) so the first [handleRemoveBackground] tap usually finds it
     * ready instead of triggering — and briefly failing on — the download then. No-op
     * on platforms without an optional model, and when nothing image-like was attached.
     */
    private fun maybeWarmUpBackgroundRemoval(files: List<AttachmentPendingFile>) {
        // Support is re-checked inside warmUpBackgroundRemoval() (a no-op on platforms
        // without an optional model), so here we only gate on having an image.
        val hasImage = files.any {
            it is AttachmentPendingFile.FileImage || it is AttachmentPendingFile.Gallery
        }
        if (hasImage) warmUpBackgroundRemoval()
    }

    /**
     * Remove the background from the current image attachment via on-device
     * segmentation, then swap it for a transparent-PNG cut-out tagged as a sticker.
     *
     * Same swap shape as [handleApplyCropResult] but the bytes come from
     * [removeBackground] (run off the main thread by the platform actual) instead
     * of an editor result bus. The result is written as a `.png` temp so the
     * alpha survives, and `forceSticker = true` is carried on the swapped image so
     * the send path tags it a sticker even if a downstream re-encode flattens
     * fringe alpha. On a null result (unsupported platform, no subject, or model
     * unavailable) the original attachment is left untouched and a soft error is
     * surfaced.
     */
    fun handleRemoveBackground(action: ConversationListUiAction.RemoveBackgroundAttachment) {
        scope.launch {
            val overlay = messagesUiState.value.fullScreenOverlay as? FullScreenOverlay.AttachmentData
            // Idempotency guard: the wand is disabled while running, but a rapid double-tap
            // could still launch twice within the same frame. scope is the Main dispatcher,
            // so this check-then-mark prefix runs before the first suspension point — the
            // second launch sees the id already in-flight and bails, avoiding a redundant
            // parallel segmentation and an orphaned temp file.
            if (overlay == null || action.attachmentId in overlay.processingAttachmentIds) {
                return@launch
            }
            setBackgroundRemovalInProgress(action.attachmentId, inProgress = true)
            try {
                val attachment = overlay.attachments.firstOrNull {
                    it.attachmentId == action.attachmentId
                }
                val sourcePath = when (attachment) {
                    is AttachmentPendingFile.FileImage -> attachment.file.toString()
                    is AttachmentPendingFile.Gallery -> attachment.image.file.toString()
                    else -> null
                }
                if (sourcePath == null) {
                    sendEvent(ShowErrorMessage(MR.string.chat_remove_background_failed))
                    return@launch
                }

                val srcBytes = fileOperationsProvider.readFileBytes(sourcePath)
                val cutOutBytes = removeBackground(srcBytes)
                if (cutOutBytes == null) {
                    // Soft fail: no confident subject, model not available, or
                    // unsupported platform. Leave the original image in place.
                    sendEvent(ShowErrorMessage(MR.string.chat_remove_background_failed))
                    return@launch
                }

                // The segmenter returns a full-resolution lossless PNG. The send path
                // uploads images byte-for-byte (no resize — see MessageAttachmentBuilder),
                // so persist a sticker-sized (<=512px) PNG instead: alpha-perfect at a
                // fraction of the bytes. Falls back to the original cut-out on any
                // re-encode failure so it can never block sending.
                val stickerBytes = StickerImageProcessor.downscaleCutOut(cutOutBytes)

                val tempPath = fileOperationsProvider.writeBytesToTempFile(
                    stickerBytes,
                    "cutout_image",
                    ".png",
                )
                val newFile = AttachmentPendingFile.FileImage(
                    id = action.attachmentId,
                    file = id.homebase.core.clipboard.platformFileFromPath(tempPath),
                    forceSticker = true,
                )
                val current = messagesUiState.value.fullScreenOverlay
                if (current !is FullScreenOverlay.AttachmentData) return@launch
                val newAttachments = current.attachments.map { existing ->
                    if (existing.attachmentId == action.attachmentId) newFile else existing
                }
                messagesUiState.update {
                    it.copy(fullScreenOverlay = current.copy(attachments = newAttachments))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("RemoveBackground failed", e)
                sendEvent(ShowErrorMessage(MR.string.chat_remove_background_failed))
            } finally {
                setBackgroundRemovalInProgress(action.attachmentId, inProgress = false)
            }
        }
    }

    /**
     * Toggle the editor's per-attachment "background removal in progress" marker, which
     * drives the wand-button spinner in
     * [id.homebase.chat.widget.MediaAttachmentEditor]. No-ops if the attachment
     * overlay is no longer open (e.g. the user dismissed it mid-run).
     */
    private fun setBackgroundRemovalInProgress(attachmentId: Uuid, inProgress: Boolean) {
        messagesUiState.update { state ->
            val overlay = state.fullScreenOverlay as? FullScreenOverlay.AttachmentData
                ?: return@update state
            val ids = if (inProgress) overlay.processingAttachmentIds + attachmentId
            else overlay.processingAttachmentIds - attachmentId
            state.copy(fullScreenOverlay = overlay.copy(processingAttachmentIds = ids))
        }
    }

    /* Inline trim scrubber result. */
    fun handleApplyTrimResult(action: ConversationListUiAction.ApplyTrimResult) {
        val overlay = messagesUiState.value.fullScreenOverlay
        if (overlay !is FullScreenOverlay.AttachmentData) return
        val newAttachments = overlay.attachments.map { existing ->
            if (existing.attachmentId == action.attachmentId &&
                existing is AttachmentPendingFile.FileVideo
            ) {
                existing.copy(
                    trimStartMs = action.trimStartMs,
                    trimEndMs = action.trimEndMs,
                )
            } else existing
        }
        messagesUiState.update {
            it.copy(fullScreenOverlay = overlay.copy(attachments = newAttachments))
        }
    }

    /* Send-as-sticker toggle on an image attachment. Synchronous, like the trim
     * reducer: flip the per-image forceSticker flag on the matching FileImage or
     * Gallery entry in the open editor overlay. Read at send to set
     * AttachmentInput.forceSticker. */
    fun handleToggleStickerAttachment(action: ConversationListUiAction.ToggleStickerAttachment) {
        val overlay = messagesUiState.value.fullScreenOverlay
        if (overlay !is FullScreenOverlay.AttachmentData) return
        val newAttachments = overlay.attachments.map { existing ->
            when {
                existing.attachmentId != action.attachmentId -> existing
                existing is AttachmentPendingFile.FileImage ->
                    existing.copy(forceSticker = !existing.forceSticker)
                existing is AttachmentPendingFile.Gallery ->
                    existing.copy(forceSticker = !existing.forceSticker)
                else -> existing
            }
        }
        messagesUiState.update {
            it.copy(fullScreenOverlay = overlay.copy(attachments = newAttachments))
        }
    }

    /* Audio recording */
    fun handleShowRecordingHelp() {
        sendEvent(ShowInfoMessage(MR.string.chat_message_audio_recording_help))
    }

    fun handleStartRecording(action: ConversationListUiAction.StartRecording) {
        scope.launch {
            var path: String? = null
            try {
                path = newRecordingPath(
                    "recording-${Uuid.random()}.${audioRecorder.getAudioFileExtension()}"
                )
                // Set before the mic opens, so a stop during the browser's prompt finds it.
                messagesUiState.update {
                    it.copy(recordingData = RecordingData(path = path, conversationId = action.conversationId))
                }
                audioRecorder.startRecording(path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MicrophoneBlockedException) {
                Logger.w("Microphone refused", e)
                failRecording(path, ShowErrorMessage(MR.string.chat_error_microphone_blocked))
            } catch (e: NoMicrophoneException) {
                Logger.w("No microphone", e)
                failRecording(path, ShowErrorMessage(MR.string.chat_error_no_microphone))
            } catch (e: Exception) {
                Logger.e("Failed to start recording", e)
                failRecording(path, ShowErrorMessage(MR.string.chat_error_start_recording, e.toString()))
            }
        }
    }

    private fun failRecording(path: String?, event: ShowErrorMessage) {
        sendEvent(event)
        messagesUiState.update {
            if (it.recordingData?.path == path) it.copy(recordingData = it.recordingData?.copy(startFailed = true)) else it
        }
    }

    // A slow stop must not clear the recording started after it.
    private fun clearRecording(path: String?) {
        messagesUiState.update { if (it.recordingData?.path == path) it.copy(recordingData = null) else it }
    }

    fun handleStopRecording(action: ConversationListUiAction.StopRecording) {
        scope.launch {
            val recordingData = messagesUiState.value.recordingData
            try {
                messagesUiState.update {
                    it.copy(recordingData = recordingData?.copy(isProcessing = true))
                }

                val recorded = audioRecorder.stopRecording()
                recordingData?.takeIf { recorded != null }?.let { recordingData ->
                    val audioFile = platformFileFromPath(recordingData.path)
                    // A web PlatformFile holds its own copy; the in-memory file would stay until reload.
                    if (isWeb()) fileOperationsProvider.deleteTempFile(recordingData.path)
                    var waveFormImageFile: PlatformFile? = null
                    var audioInfo: AudioFileInfo? = null
                    try {
                        audioInfo = audioWaveFormGenerator.generateWaveForm(audioFile)
                        val waveFormImageBytes = audioWaveFormGenerator.saveWaveformToPng(
                            audioInfo.waveForm,
                            1000,
                            200
                        )
                        val waveformPath =
                            "${fileOperationsProvider.scratchDir(AppCacheDirs.AUDIO)}/waveform-${Uuid.generateV4()}.png"
                        fileOperationsProvider.writeStream(waveformPath, flowOf(waveFormImageBytes))
                        waveFormImageFile = platformFileFromPath(waveformPath)
                        if (isWeb()) fileOperationsProvider.deleteTempFile(waveformPath)
                    } catch (e: Exception) {
                        Logger.e("Failed to generate waveform", e)
                    }

                    addMessageWithFiles(
                        recordingData.conversationId,
                        "",
                        listOf(
                            AttachmentPendingFile.Audio(
                                id = Uuid.random(),
                                audioFile = audioFile,
                                waveformFile = waveFormImageFile,
                                lengthSeconds = audioInfo?.getDuration()?.inWholeSeconds?.toInt()
                                    ?: 0
                            )
                        ),
                    )
                }
            } catch (e: Exception) {
                Logger.e("Failed to send recording", e)
                sendEvent(ShowErrorMessage(MR.string.chat_error_send_recording, e.message ?: ""))
            }
            clearRecording(recordingData?.path)
        }
    }

    fun handleCancelRecording() {
        scope.launch {
            try {
                audioRecorder.stopRecording()
                messagesUiState.value.recordingData?.path?.let { fileOperationsProvider.deleteTempFile(it) }
            } catch (_: Exception) {
                // ignore
            }
            messagesUiState.update { it.copy(recordingData = null) }
        }
    }
}

// The send path types a pasted file by its extension, so a GIF must keep ".gif" to be sent as one and animate.
internal fun clipboardImageSuffix(bytes: ByteArray): String =
    when (contentTypeFromBytes(bytes)) {
        "image/gif" -> ".gif"
        "image/jpeg" -> ".jpg"
        "image/webp" -> ".webp"
        else -> ".png"
    }

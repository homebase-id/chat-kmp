package id.homebase.core.ui.screens.feed.widget

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import id.homebase.core.ui.ViewerPresence
import id.homebase.core.ui.viewerOverScreen
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.widget.FullScreenMediaViewer
import id.homebase.chat.widget.FullScreenVideoPlayer
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.mediaSource
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.api.file.scratchDir
import id.homebase.api.util.safeFileName
import id.homebase.chat.widget.ChatFilePreview
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.util.AlbumSaveResult
import id.homebase.core.util.AlbumSaver
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.saveFile
import id.homebase.core.util.showSaveFailed
import id.homebase.core.util.showSavedTo
import id.homebase.core.widget.ScreenBackHandler
import id.homebase.resources.MR
import id.homebase.resources.chat_error_downloading_file
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Instant

// A SharedTransitionLayout + AnimatedContent that SWAPS the screen for the viewer, which is what supplies the
// scopes the shared chat viewers require. Because the swap disposes [content], any scroll state that must
// survive a dismiss has to be hoisted above this host.
@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
internal fun FeedMediaFullScreenHost(
    overlay: FullScreenOverlay?,
    filePost: FeedPostItem?,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit,
    content: @Composable (SharedTransitionScope, AnimatedVisibilityScope) -> Unit,
) {
    val fadeSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val hostScope = rememberCoroutineScope()
    SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = overlay,
            contentKey = { target ->
                when (target) {
                    null -> "feed"
                    is FullScreenOverlay.ViewMessageData -> "image"
                    is FullScreenOverlay.VideoPlayerData -> "video"
                    is FullScreenOverlay.AttachmentData -> "attachment"
                    is FullScreenOverlay.FilePreviewData -> "pdf"
                    is FullScreenOverlay.ViewOnceViewer -> "viewOnce"
                }
            },
            transitionSpec = { viewerOverScreen(opening = targetState != null, fadeSpec) },
        ) { target ->
            // Every overlay takes the window, its file previews too, not only what draws a viewer's backdrop.
            // Back is registered as the viewer opens, so it outranks the screen's own; off as it fades out, so a second
            // Back reaches the screen.
            if (target != null) {
                ViewerPresence.TakeWindow()
                ScreenBackHandler(enabled = transition.targetState == EnterExitState.Visible, onBack = onDismiss)
            }
            when (target) {
                null -> CompositionLocalProvider(LocalFeedSnackbar provides snackbarHostState) {
                    content(this@SharedTransitionLayout, this@AnimatedContent)
                }

                // Share / save / delete need a feed-side action service to decrypt a payload to a file; until
                // that exists no handler is passed, so those controls stay hidden rather than dead.
                is FullScreenOverlay.ViewMessageData -> FullScreenMediaViewer(
                    data = target,
                    onDismiss = onDismiss,
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@AnimatedContent,
                )

                is FullScreenOverlay.VideoPlayerData -> FullScreenVideoPlayer(
                    data = target,
                    onDismiss = onDismiss,
                    uploadStatus = null,
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@AnimatedContent,
                )

                // Chat-composer overlay; [feedMediaOverlay] never produces it.
                is FullScreenOverlay.AttachmentData -> Unit
                is FullScreenOverlay.FilePreviewData ->
                    filePost?.let { FeedFilePreview(target, it, snackbarHostState, hostScope, onDismiss) }

                is FullScreenOverlay.ViewOnceViewer -> Unit
            }
        }
    }
}

internal fun feedMediaOverlay(
    post: FeedPostItem,
    index: Int,
    title: String,
): FullScreenOverlay? {
    val mediaPayloads = post.payloads
        .filter { it.key.startsWith(FeedProtocol.MediaPayloadKeyPrefix) }
    val payload = mediaPayloads.getOrNull(index) ?: return null

    val source = post.mediaSource()

    if (payload.isFeedFile()) {
        val name = payload.feedFileName()
        val kind = payload.feedFilePreviewKind() ?: return null
        return FullScreenOverlay.FilePreviewData(
            messageId = post.id,
            fileId = post.fileId,
            payloadKey = payload.key,
            title = name,
            name = name,
            kind = kind,
            userDate = Instant.fromEpochMilliseconds(post.userDateMs),
        )
    }

    return if (payload.isVideo()) {
        FullScreenOverlay.VideoPlayerData(
            fileId = post.fileId,
            driveId = source.driveId,
            payloadKey = payload.key,
            keyHeader = if (post.isEncrypted) payload.keyHeaderIn(post.keyHeader) else KeyHeader.empty(),
            payload = payload,
            isEncrypted = post.isEncrypted,
            peer = source.peer,
            title = title,
            userDate = Instant.fromEpochMilliseconds(post.userDateMs),
            caption = post.caption,
        )
    } else {
        FullScreenOverlay.ViewMessageData(
            messageId = post.id,
            title = title,
            userDate = Instant.fromEpochMilliseconds(post.userDateMs),
            content = post.caption,
            fileId = post.fileId,
            driveId = source.driveId,
            payloads = mediaPayloads.filterNot { it.isFeedFile() },
            keyHeader = post.keyHeader,
            selectedPayloadKey = payload.key,
            isEncrypted = post.isEncrypted,
            peer = source.peer,
        )
    }
}

@Composable
private fun FeedFilePreview(
    data: FullScreenOverlay.FilePreviewData,
    post: FeedPostItem,
    snackbarHostState: SnackbarHostState,
    hostScope: CoroutineScope,
    onDismiss: () -> Unit,
) {
    val payloadReader = koinInject<PayloadReader>()
    val fileOps = koinInject<FileOperationsProvider>()
    val albumSaver = koinInject<AlbumSaver>()
    val fileSystemHandler = getUriHandler()
    val scope = rememberCoroutineScope()
    var filePath by remember(data) { mutableStateOf<String?>(null) }
    var isSaving by remember(data) { mutableStateOf(false) }
    val payload = remember(data, post) { post.payloads.firstOrNull { it.key == data.payloadKey } }

    LaunchedEffect(data) {
        val source = post.mediaSource()
        val keyHeader = payload?.let(post::payloadKeyHeader) ?: KeyHeader.empty()
        val path = "${fileOps.scratchDir(AppCacheDirs.DOWNLOADS)}/preview_${data.fileId}_${data.payloadKey}.${extensionForContentType(payload?.contentType)}"
        val written = try {
            payload != null && payloadReader.toFile(
                at = PayloadLocation.of(source.driveId, post.fileId, source.peer),
                key = data.payloadKey,
                keyHeader = keyHeader,
                outputPath = path,
                cache = false,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = "FeedFilePreview") { "decrypt failed key=${data.payloadKey}" }
            false
        }
        if (written) {
            filePath = path
        } else {
            hostScope.launch { snackbarHostState.showSnackbar(TranslationUtil.getString(MR.string.chat_error_downloading_file)) }
            onDismiss()
        }
    }

    Box(Modifier.fillMaxSize()) {
        ChatFilePreview(
            title = data.title,
            kind = data.kind,
            userDate = data.userDate,
            filePath = filePath,
            isDownloading = isSaving,
            onDownload = {
                val file = filePath ?: return@ChatFilePreview
                if (isSaving) return@ChatFilePreview
                isSaving = true
                scope.launch {
                    try {
                        when (val saved = albumSaver.saveFile(file, safeFileName(data.name), asked = true, fileOps = fileOps)) {
                            is AlbumSaveResult.Saved -> snackbarHostState.showSavedTo(saved.location)
                            is AlbumSaveResult.Refused -> fileSystemHandler.offerRefused(
                                saved,
                                onError = { e -> scope.launch { snackbarHostState.showSaveFailed(e.message) } },
                            )
                            AlbumSaveResult.Cancelled -> Unit
                            AlbumSaveResult.WriteFailed -> snackbarHostState.showSaveFailed(null)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        snackbarHostState.showSaveFailed(e.message)
                    } finally {
                        isSaving = false
                    }
                }
            },
            onDismiss = onDismiss,
        )
        SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter))
    }
}

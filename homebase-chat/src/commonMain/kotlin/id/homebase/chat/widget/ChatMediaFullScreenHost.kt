package id.homebase.chat.widget

import id.homebase.api.client.payload.PayloadReader
import id.homebase.core.clipboard.canCopyImageToClipboard
import id.homebase.api.video.playableContentType
import id.homebase.api.video.playableFileName
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.KeyHeader
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationsettings.SharedMediaItem
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.util.AlbumSaveResult
import id.homebase.core.util.AlbumSaver
import id.homebase.core.util.saveFileName
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.saveReceived
import id.homebase.core.util.showSaveFailed
import id.homebase.core.util.showSavedTo
import id.homebase.core.vault.VaultFileSaver
import id.homebase.core.widget.ScreenBackHandler
import id.homebase.resources.MR
import id.homebase.resources.chat_error_copy_image
import id.homebase.resources.chat_image_copied
import id.homebase.resources.conversation_media_go_to_message
import id.homebase.resources.error_unknown
import id.homebase.resources.file_share_failed
import id.homebase.resources.vault_save_failed
import id.homebase.resources.vault_save_to
import id.homebase.resources.vault_saved
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import org.jetbrains.compose.resources.stringResource

/**
 * Full-screen viewer for a shared-media item, laid over [content]. Reuses the chat
 * [FullScreenMediaViewer] (zoom/pan, video) and wires its Save/Share actions to the same
 * platform handlers the conversation uses. [content] wraps its tiles in [SharedMediaHero.Tile]
 * so the opened tile morphs into the viewer and back.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun ChatMediaFullScreenHost(
    item: SharedMediaItem?,
    driveId: Uuid,
    title: String,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit,
    onNavigateToMessage: ((messageId: Uuid) -> Unit)? = null,
    content: @Composable (SharedMediaHero) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        SharedMediaOverlay(item, onDismiss, Modifier.fillMaxSize(), content) { shown, sharedTransitionScope, animatedVisibilityScope ->
            SharedMediaViewer(
                item = shown,
                driveId = driveId,
                title = title,
                snackbarHostState = snackbarHostState,
                onDismiss = onDismiss,
                onNavigateToMessage = onNavigateToMessage,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
            )
        }
        // The only host for [snackbarHostState]: a second one under the fading viewer would draw it twice.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun SharedMediaOverlay(
    item: SharedMediaItem?,
    onDismiss: () -> Unit,
    modifier: Modifier,
    content: @Composable (SharedMediaHero) -> Unit,
    viewer: @Composable (SharedMediaItem, SharedTransitionScope, AnimatedVisibilityScope) -> Unit,
) {
    val transition = updateTransition(item, label = "sharedMediaViewer")
    SharedTransitionLayout(modifier = modifier) {
        val hero = remember(transition) { SharedMediaHero(this, transition) }
        content(hero)
        // After [content] so it outranks the screen's own handlers while the viewer is open.
        ScreenBackHandler(enabled = item != null, onBack = onDismiss)
        transition.AnimatedVisibility(
            visible = { it != null },
            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
        ) {
            // Exiting, the target is already null; keep showing the item being closed.
            val shown = transition.targetState ?: transition.currentState ?: return@AnimatedVisibility
            viewer(shown, this@SharedTransitionLayout, this)
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Stable
class SharedMediaHero internal constructor(
    private val sharedTransitionScope: SharedTransitionScope,
    private val transition: Transition<SharedMediaItem?>,
) {
    // Hidden while its item is open so tile and viewer swap on one transition; [modifier] keeps the slot sized.
    @Composable
    fun Tile(
        item: SharedMediaItem,
        modifier: Modifier,
        content: @Composable (SharedTransitionScope, AnimatedVisibilityScope) -> Unit,
    ) {
        Box(modifier) {
            transition.AnimatedVisibility(
                visible = { it?.fileId != item.fileId || it.payload.key != item.payload.key },
                enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                content(sharedTransitionScope, this)
            }
        }
    }
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalEncodingApi::class,
)
@Composable
private fun SharedMediaViewer(
    item: SharedMediaItem,
    driveId: Uuid,
    title: String,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit,
    onNavigateToMessage: ((messageId: Uuid) -> Unit)?,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val scope = rememberCoroutineScope()
    val actionService = org.koin.compose.koinInject<ChatMessageActionService>()
    val fileSystemHandler = getUriHandler()
    val saveItem = rememberSharedMediaSaver(driveId, snackbarHostState)
    val activation = org.koin.compose.koinInject<OptionalDriveActivation>()
    val vaultActive by remember(activation) { activation.isActivatedFlow(vaultLabeledDrive) }
        .collectAsStateWithLifecycle(false)
    val vaultFileSaver = org.koin.compose.koinInject<VaultFileSaver>()

    val ext = remember(item) { extensionForContentType(item.payload.contentType) }

    val share: () -> Unit = {
        scope.launch {
            try {
                val iv = item.payload.iv?.bytes ?: return@launch
                val path = actionService.exportToShareOutbound(
                    item.fileId, item.payload, KeyHeader(iv, item.keyHeader.aesKey), ".$ext"
                )
                if (path != null) {
                    fileSystemHandler.shareFile(
                        file = Path(path),
                        onError = { e ->
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    TranslationUtil.getString(
                                        MR.string.file_share_failed,
                                        e.message ?: TranslationUtil.getString(MR.string.error_unknown),
                                    )
                                )
                            }
                        },
                    )
                } else {
                    snackbarHostState.showSnackbar(
                        TranslationUtil.getString(MR.string.file_share_failed, TranslationUtil.getString(MR.string.error_unknown)),
                    )
                }
            } catch (e: Exception) {
                snackbarHostState.showSnackbar(
                    TranslationUtil.getString(
                        MR.string.file_share_failed,
                        e.message ?: TranslationUtil.getString(MR.string.error_unknown),
                    )
                )
            }
        }
    }
    val saveToVault: (() -> Unit)? = if (vaultActive) {
        {
            scope.launch {
                val saved = try {
                    val iv = item.payload.iv?.bytes
                    val contentType = item.payload.playableContentType
                    val path = if (iv != null && contentType != null) {
                        actionService.exportToUploadTemp(
                            item.fileId, item.payload, KeyHeader(iv, item.keyHeader.aesKey), "vault_", ".$ext"
                        )
                    } else null
                    path != null && vaultFileSaver.save(
                        path,
                        contentType!!,
                        saveFileName(item.payload.playableFileName(item.payload.filename()), contentType, item.date.toEpochMilliseconds()),
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                snackbarHostState.showSnackbar(
                    TranslationUtil.getString(if (saved) MR.string.vault_saved else MR.string.vault_save_failed)
                )
            }
        }
    } else null
    val goToMessage = onNavigateToMessage?.let { cb -> { cb(item.messageId) } }

    val video = remember(item, driveId, title) { item.videoPlayerData(driveId, title) }
    if (video != null) {
        FullScreenVideoPlayer(
            data = video,
            onDismiss = onDismiss,
            onSave = { saveItem(item) },
            onShare = share,
            menuItems = listOfNotNull(
                goToMessage?.let {
                    ViewerMenuItem(stringResource(MR.string.conversation_media_go_to_message), Icons.AutoMirrored.Filled.Chat, onClick = it)
                },
                saveToVault?.let { ViewerMenuItem(stringResource(MR.string.vault_save_to), Icons.Filled.Lock, onClick = it) },
            ),
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
        )
        return
    }

    FullScreenMediaViewer(
        uncropsTile = true,
        data = FullScreenOverlay.ViewMessageData(
            messageId = item.fileId,
            title = title,
            userDate = item.date,
            content = "",
            fileId = item.fileId,
            driveId = driveId,
            payloads = listOf(item.payload),
            keyHeader = item.keyHeader,
            selectedPayloadKey = item.payload.key,
        ),
        onShare = { _, _ -> share() },
        onSave = { _, _ -> saveItem(item) },
        onSaveToVault = saveToVault?.let { save -> { _, _ -> save() } },
        onCopyImage = if (canCopyImageToClipboard) { _, _ ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val copied = actionService.copyImagePayloadToClipboard(item.fileId, item.payload, item.keyHeader)
                snackbarHostState.showSnackbar(
                    TranslationUtil.getString(if (copied) MR.string.chat_image_copied else MR.string.chat_error_copy_image)
                )
            }
        } else null,
        onDelete = { onDismiss() },
        onDismiss = onDismiss,
        onNavigateToMessage = goToMessage,
        sharedTransitionScope = sharedTransitionScope,
        animatedVisibilityScope = animatedVisibilityScope,
    )
}

// A video not uploaded yet has no iv to read it with; the photo viewer shows it as pending.
internal fun SharedMediaItem.videoPlayerData(driveId: Uuid, title: String): FullScreenOverlay.VideoPlayerData? {
    val iv = payload.iv?.bytes ?: return null
    if (!payload.isVideo()) return null
    return FullScreenOverlay.VideoPlayerData(
        fileId = fileId,
        driveId = driveId,
        payloadKey = payload.key,
        keyHeader = KeyHeader(iv, keyHeader.aesKey),
        payload = payload,
        messageId = messageId,
        title = title,
        userDate = date,
    )
}

/**
 * Returns a "save this attachment to the device" action, wired to the same
 * decrypt-stream + platform save the chat uses. For non-viewable attachments
 * (files) where there's no full-screen viewer to host the Save button.
 */
@OptIn(ExperimentalEncodingApi::class)
@Composable
fun rememberSharedMediaSaver(
    driveId: Uuid,
    snackbarHostState: SnackbarHostState,
): (SharedMediaItem) -> Unit {
    val scope: CoroutineScope = rememberCoroutineScope()
    val payloadReader = org.koin.compose.koinInject<PayloadReader>()
    val fileOps = org.koin.compose.koinInject<FileOperationsProvider>()
    val albumSaver = org.koin.compose.koinInject<AlbumSaver>()
    val fileSystemHandler = getUriHandler()
    return remember(driveId) {
        { item ->
            scope.launch {
                try {
                    val iv = item.payload.iv?.bytes ?: return@launch
                    val saved = albumSaver.saveReceived(
                        payloadReader, fileOps, driveId, item.fileId, item.payload, KeyHeader(iv, item.keyHeader.aesKey),
                        item.date.toEpochMilliseconds(),
                    )
                    when (saved) {
                        is AlbumSaveResult.Saved -> snackbarHostState.showSavedTo(saved.location)
                        is AlbumSaveResult.Refused ->
                            fileSystemHandler.offerRefused(saved, onError = { e -> scope.launch { snackbarHostState.showSaveFailed(e.message) } })
                        AlbumSaveResult.Cancelled -> Unit
                        AlbumSaveResult.WriteFailed -> snackbarHostState.showSaveFailed(null)
                    }
                } catch (e: Exception) {
                    snackbarHostState.showSaveFailed(e.message)
                }
            }
        }
    }
}

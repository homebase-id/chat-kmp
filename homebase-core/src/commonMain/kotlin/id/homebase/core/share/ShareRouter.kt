package id.homebase.core.share

import co.touchlab.kermit.Logger
import id.homebase.api.file.systemFileSystem
import id.homebase.core.moments.services.MomentCreateFlowState
import id.homebase.core.notifications.AppNavigator
import id.homebase.core.notifications.NotificationNavigationEvent.OpenConversation.Source
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.session.getOrNull
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.ui.screens.filesync.FilesyncShareFlowState
import id.homebase.core.ui.screens.feed.PostComposeShareFlowState
import id.homebase.core.ui.screens.vault.VaultSharedFile
import id.homebase.core.ui.screens.vault.VaultShareFlowState
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import kotlin.uuid.Uuid

/** Sends a share to its app. Each destination owns one branch; a share with no app, or one its app can't take, opens the picker. */
class ShareRouter(
    private val navigator: AppNavigator,
    private val shareContentProcessor: ShareContentProcessor,
    private val webDropShareFlowState: WebDropShareFlowState,
    private val filesyncShareFlowState: FilesyncShareFlowState,
    private val vaultShareFlowState: VaultShareFlowState,
    private val feedEnabled: StateFlow<Boolean>,
    private val identitySession: IdentitySessionScope,
    private val scope: CoroutineScope,
) {
    fun route(destination: ShareDestination?, conversationIds: List<String> = emptyList()) {
        Logger.i(tag = TAG) { "Share route: ${destination ?: "picker"}" }
        waitingForSession?.cancel()
        when (destination) {
            null -> navigator.navigateToSharePicker()
            ShareDestination.Chat -> chat(conversationIds)
            ShareDestination.Moments -> scope.launch { moments() }
            ShareDestination.WebDrop -> scope.launch { webDrop() }
            ShareDestination.Feed -> feed()
            ShareDestination.Filesync -> scope.launch { filesync() }
            ShareDestination.Vault -> scope.launch { vault() }
        }
    }

    private fun chat(conversationIds: List<String>) {
        val first = conversationIds.firstOrNull() ?: return navigator.navigateToSharePicker()
        navigator.navigateToConversation(first, Source.ShareIntent)
    }

    private suspend fun moments() {
        val descriptor = shareContentProcessor.claimPendingContent(::isAppShare)
        if (descriptor == null) {
            Logger.w(tag = TAG) { "Moment share: no pending media to compose" }
            return
        }
        openMoment(descriptor, overCurrent = false)
    }

    /** Opens the app a share staged in the app is for, its composer over the screen it came from; false, with the share cleaned up, when that app can't take it. */
    fun openStaged(descriptor: SharedContentDescriptor): Boolean {
        when (descriptor.destination) {
            ShareDestination.Moments -> openMoment(descriptor, overCurrent = true)
            ShareDestination.Vault -> openVault(descriptor)
            ShareDestination.Feed -> return openPost(descriptor)
            else -> return false.also { shareContentProcessor.cleanup(descriptor) }
        }
        return true
    }

    private fun openMoment(descriptor: SharedContentDescriptor, overCurrent: Boolean) {
        val draft = MomentCreateFlowState.Draft(attachments = sharedAttachments(descriptor), description = descriptor.text ?: "", share = descriptor)
        whenSessionOpen<MomentCreateFlowState> {
            it.setDraft(draft)
            navigator.navigateToMomentCompose(overCurrent)
        }
    }

    private fun openPost(descriptor: SharedContentDescriptor): Boolean {
        val draft = feedDraft(descriptor) ?: return false.also { shareContentProcessor.cleanup(descriptor) }
        whenSessionOpen<PostComposeShareFlowState> { state ->
            state.setDraft(draft.copy(share = descriptor))
            navigator.navigateToPostCompose(overCurrent = true)
        }
        return true
    }

    private fun feed() {
        val pending = shareContentProcessor.readPendingContent()
        if (pending == null || !pending.hasSendableContent()) {
            Logger.w(tag = TAG) { "Feed share: no pending content to compose" }
            return
        }
        whenSessionOpen<PostComposeShareFlowState> { state ->
            scope.launch {
                val descriptor = shareContentProcessor.claimPendingContent { isForAnApp(it) && feedDraft(it) != null }
                if (descriptor == null) {
                    Logger.w(tag = TAG) { "Feed share: Feed is off or can't post this share" }
                    return@launch navigator.navigateToSharePicker()
                }
                state.setDraft(feedDraft(descriptor)!!.copy(share = descriptor))
                navigator.navigateToPostCompose()
            }
        }
    }

    fun feedCanTakePendingShare(): Boolean = shareContentProcessor.readPendingContent()?.let(::feedDraft) != null

    private fun feedDraft(descriptor: SharedContentDescriptor): PostComposeShareFlowState.Draft? =
        if (!feedEnabled.value) null else feedShareDraft(
            descriptor.resolveMessageBody(),
            descriptor.fileNames.zip(descriptor.mimeTypes).map { (name, mime) -> shareContentProcessor.resolveFilePath(name) to mime },
        )

    private fun sharedAttachments(descriptor: SharedContentDescriptor) =
        descriptor.fileNames.zip(descriptor.mimeTypes).map { (name, mime) ->
            sharedMediaAttachment(shareContentProcessor.resolveFilePath(name), mime)
        }

    private var waitingForSession: Job? = null

    // The drafts are identity-scoped: on a cold start the share arrives before the session opens.
    private inline fun <reified T : Any> whenSessionOpen(crossinline block: (T) -> Unit) {
        identitySession.getOrNull<T>()?.let { return block(it) }
        waitingForSession = scope.launch { block(identitySession.currentScope.filterNotNull().first().get<T>()) }
    }

    private suspend fun webDrop() {
        val descriptor = shareContentProcessor.claimPendingContent(::isAppShare)
        if (descriptor != null) {
            webDropShareFlowState.setDraft(
                descriptor.fileNames.zip(descriptor.mimeTypes).map { (name, mime) ->
                    val path = shareContentProcessor.resolveFilePath(name)
                    PickedDropFile(path, name.substringAfterLast('/'), mime, systemFileSystem.metadataOrNull(path.toPath())?.size ?: 0)
                },
                share = descriptor,
            )
        }
        navigator.navigateToWebDropCompose()
    }

    private suspend fun filesync() {
        val descriptor = shareContentProcessor.claimPendingContent(::isAppShare)
        if (descriptor == null) {
            Logger.w(tag = TAG) { "Filesync share: no pending files" }
            return navigator.navigateToSharePicker()
        }
        filesyncShareFlowState.setDraft(descriptor.fileNames.map { platformFileFromPath(shareContentProcessor.resolveFilePath(it)) }, share = descriptor)
        navigator.navigateToFilesyncShare()
    }

    // Vault cleans up the claimed share once its files are added or the add is cancelled.
    private suspend fun vault() {
        val descriptor = shareContentProcessor.claimPendingContent(::isAppShare)
        if (descriptor == null) {
            Logger.w(tag = TAG) { "Vault share: no pending files, or they are for a conversation" }
            return navigator.navigateToSharePicker()
        }
        openVault(descriptor)
    }

    /** Opens Vault's add flow for a share already claimed, or staged in the app: Vault asks for the section. */
    private fun openVault(descriptor: SharedContentDescriptor) {
        // A share still waiting on Vault joins this one instead of being replaced.
        val share = vaultShareFlowState.consume()?.share?.let { waiting ->
            descriptor.copy(fileNames = waiting.fileNames + descriptor.fileNames, mimeTypes = waiting.mimeTypes + descriptor.mimeTypes)
        } ?: descriptor
        val files = share.fileNames.zip(share.mimeTypes) { name, mime ->
            VaultSharedFile(platformFileFromPath(shareContentProcessor.resolveFilePath(name)), mime.startsWith("image/"))
        }
        vaultShareFlowState.setDraft(files, share = share)
        navigator.navigateToVaultAdd()
    }

    private companion object {
        const val TAG = "ShareRouter"
    }
}

// A share with target conversations is the chat's to send, whichever link reaches the router. The iOS
// extension fills the target with a placeholder for app shares, so only conversation ids count.
private fun isForAnApp(d: SharedContentDescriptor) = d.allTargetConversationIds().none { Uuid.parseOrNull(it) != null }

internal fun isAppShare(d: SharedContentDescriptor) = d.fileNames.isNotEmpty() && isForAnApp(d)

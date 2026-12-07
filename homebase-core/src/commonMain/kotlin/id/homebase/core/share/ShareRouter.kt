package id.homebase.core.share

import co.touchlab.kermit.Logger
import id.homebase.core.moments.services.MomentCreateFlowState
import id.homebase.core.notifications.AppNavigator
import id.homebase.core.notifications.NotificationNavigationEvent.OpenConversation.Source
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.session.getOrNull
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.ui.screens.filesync.FilesyncShareFlowState
import id.homebase.core.ui.screens.feed.PostComposeShareFlowState
import id.homebase.core.ui.screens.vault.VaultShareDraft
import id.homebase.core.ui.screens.vault.VaultShareFlowState
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
            ShareDestination.Moments -> moments()
            ShareDestination.WebDrop -> webDrop()
            ShareDestination.Feed -> feed()
            ShareDestination.Filesync -> filesync()
            ShareDestination.Vault -> scope.launch { vault() }
        }
    }

    private fun chat(conversationIds: List<String>) {
        val first = conversationIds.firstOrNull() ?: return navigator.navigateToSharePicker()
        navigator.navigateToConversation(first, Source.ShareIntent)
    }

    // No cleanup(): that deletes the staged files, which the composer still needs.
    private fun moments() {
        val descriptor = shareContentProcessor.readPendingContent()
        if (descriptor == null || descriptor.fileNames.isEmpty()) {
            Logger.w(tag = TAG) { "Moment share: no pending media to compose" }
            return
        }
        val draft = MomentCreateFlowState.Draft(attachments = sharedAttachments(descriptor), description = descriptor.text ?: "")
        whenSessionOpen<MomentCreateFlowState> {
            it.setDraft(draft)
            navigator.navigateToMomentCompose()
        }
    }

    private fun feed() {
        val descriptor = shareContentProcessor.readPendingContent()
        if (descriptor == null || !descriptor.hasSendableContent()) {
            Logger.w(tag = TAG) { "Feed share: no pending content to compose" }
            return
        }
        whenSessionOpen<PostComposeShareFlowState> { state ->
            val draft = feedDraft(descriptor)
            if (draft == null) {
                Logger.w(tag = TAG) { "Feed share: Feed is off or can't post this share" }
                navigator.navigateToSharePicker()
            } else {
                state.setDraft(draft)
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

    private fun webDrop() {
        val descriptor = shareContentProcessor.readPendingContent()
        if (descriptor != null) {
            webDropShareFlowState.setDraft(
                descriptor.fileNames.zip(descriptor.mimeTypes).map { (name, mime) ->
                    PickedDropFile(shareContentProcessor.resolveFilePath(name), name.substringAfterLast('/'), mime, size = 0)
                }
            )
        }
        navigator.navigateToWebDropCompose()
    }

    private fun filesync() {
        val descriptor = shareContentProcessor.readPendingContent()
        if (descriptor == null || descriptor.fileNames.isEmpty()) {
            Logger.w(tag = TAG) { "Filesync share: no pending files" }
            return navigator.navigateToSharePicker()
        }
        filesyncShareFlowState.setDraft(descriptor.fileNames.map { platformFileFromPath(shareContentProcessor.resolveFilePath(it)) })
        navigator.navigateToFilesyncShare()
    }

    // Vault cleans up the claimed share once its files are added or the add is cancelled.
    private suspend fun vault() {
        val descriptor = shareContentProcessor.claimPendingContent(::isAppShare)
        if (descriptor == null) {
            Logger.w(tag = TAG) { "Vault share: no pending files, or they are for a conversation" }
            return navigator.navigateToSharePicker()
        }
        val (images, documents) = descriptor.fileNames.zip(descriptor.mimeTypes)
            .map { (name, mime) -> platformFileFromPath(shareContentProcessor.resolveFilePath(name)) to mime }
            .partition { (_, mime) -> mime.startsWith("image/") }
        vaultShareFlowState.setDraft(VaultShareDraft(images.map { it.first }, documents.map { it.first }, descriptor))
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

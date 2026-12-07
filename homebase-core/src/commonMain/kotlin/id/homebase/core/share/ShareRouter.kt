package id.homebase.core.share

import co.touchlab.kermit.Logger
import id.homebase.api.file.systemFileSystem
import id.homebase.core.moments.services.MomentCreateFlowState
import id.homebase.core.notifications.AppNavigator
import id.homebase.core.notifications.NotificationNavigationEvent.OpenConversation.Source
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import kotlin.uuid.Uuid

/** Sends a share to its app. Each destination owns one branch; those without a handler open the picker. */
class ShareRouter(
    private val navigator: AppNavigator,
    private val shareContentProcessor: ShareContentProcessor,
    private val webDropShareFlowState: WebDropShareFlowState,
    private val identitySession: IdentitySessionScope,
    private val scope: CoroutineScope,
) {
    fun route(destination: ShareDestination?, conversationIds: List<String> = emptyList()) {
        Logger.i(tag = TAG) { "Share route: ${destination ?: "picker"}" }
        when (destination) {
            null -> navigator.navigateToSharePicker()
            ShareDestination.Chat -> chat(conversationIds)
            ShareDestination.Moments -> scope.launch { moments() }
            ShareDestination.WebDrop -> scope.launch { webDrop() }
            ShareDestination.Filesync, ShareDestination.Vault, ShareDestination.Feed -> navigator.navigateToSharePicker()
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
        val attachments = descriptor.fileNames.zip(descriptor.mimeTypes).map { (name, mime) ->
            sharedMediaAttachment(shareContentProcessor.resolveFilePath(name), mime)
        }
        val draft = MomentCreateFlowState.Draft(attachments = attachments, description = descriptor.text ?: "", share = descriptor)
        // The draft is identity-scoped; on a cold start the session is not open yet.
        val session = identitySession.currentScope.filterNotNull().first()
        session.get<MomentCreateFlowState>().setDraft(draft)
        navigator.navigateToMomentCompose()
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

    private companion object {
        const val TAG = "ShareRouter"
    }
}

// A share with target conversations is the chat's to send, whichever link reaches the router. The iOS
// extension fills the target with a placeholder for app shares, so only conversation ids count.
private fun isAppShare(d: SharedContentDescriptor) =
    d.fileNames.isNotEmpty() && d.allTargetConversationIds().none { Uuid.parseOrNull(it) != null }

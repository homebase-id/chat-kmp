package id.homebase.core.share

import co.touchlab.kermit.Logger
import id.homebase.core.moments.services.MomentCreateFlowState
import id.homebase.core.notifications.AppNavigator
import id.homebase.core.notifications.NotificationNavigationEvent.OpenConversation.Source
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.session.getOrNull
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
            ShareDestination.Moments -> moments()
            ShareDestination.WebDrop -> webDrop()
            ShareDestination.Filesync, ShareDestination.Vault, ShareDestination.Feed -> navigator.navigateToSharePicker()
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
        val attachments = shareContentProcessor.stagedFiles(descriptor).map {
            sharedMediaAttachment(it.path, it.mimeType, it.name)
        }
        val draft = MomentCreateFlowState.Draft(attachments = attachments, description = descriptor.text ?: "")
        val open = identitySession.getOrNull<MomentCreateFlowState>()
        if (open != null) {
            open.setDraft(draft)
            navigator.navigateToMomentCompose()
            return
        }
        // Cold start: the session is not open yet. The draft is identity-scoped, so wait for the scope.
        scope.launch {
            val session = identitySession.currentScope.filterNotNull().first()
            session.get<MomentCreateFlowState>().setDraft(draft)
            navigator.navigateToMomentCompose()
        }
    }

    private fun webDrop() {
        val descriptor = shareContentProcessor.readPendingContent()
        if (descriptor != null) {
            webDropShareFlowState.setDraft(
                shareContentProcessor.stagedFiles(descriptor).map {
                    PickedDropFile(it.path, it.name ?: it.path.substringAfterLast('/'), it.mimeType, size = 0)
                }
            )
        }
        navigator.navigateToWebDropCompose()
    }

    private companion object {
        const val TAG = "ShareRouter"
    }
}

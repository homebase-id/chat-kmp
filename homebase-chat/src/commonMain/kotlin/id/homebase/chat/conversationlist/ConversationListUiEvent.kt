package id.homebase.chat.conversationlist

import id.homebase.core.util.AlbumSaveResult
import id.homebase.core.util.FailureReason
import id.homebase.core.util.failureReason
import kotlin.uuid.Uuid
import id.homebase.api.common.OdinId
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.data.MessageUiModel
import org.jetbrains.compose.resources.StringResource

sealed interface ConversationListUiEvent {
    data object NavigateBack : ConversationListUiEvent
    data object NavigateToNewConversation : ConversationListUiEvent
    data class NavigateToContactInfo(val odinId: String) : ConversationListUiEvent
    data class NavigateToGroupSettings(val conversationId: String) : ConversationListUiEvent
    data class NavigateToConversationSettings(val conversationId: String) : ConversationListUiEvent
    data class NavigateToMessageInfo(val message: MessageUiModel) : ConversationListUiEvent
    data class ShowErrorMessage(val res: StringResource, val detail: String? = null, val reason: FailureReason? = null) : ConversationListUiEvent {
        constructor(res: StringResource, e: Throwable) : this(res, reason = e.failureReason())
    }
    /**
     * Snackbar. [action] is dispatched back through `onAction` when the user taps
     * [actionLabel] — a plain value rather than a lambda so the event stays
     * comparable and testable off-device.
     */
    data class ShowInfoMessage(
        val res: StringResource,
        val actionLabel: StringResource? = null,
        val action: ConversationListUiAction? = null,
    ) : ConversationListUiEvent
    data class ShareText(val text: String) : ConversationListUiEvent
    data class ShareFile(val filePath: String) : ConversationListUiEvent
    data class OpenFile(val filePath: String) : ConversationListUiEvent
    /** The person's own file, which the save leaves alone. */
    data class SaveFileToDevice(val filePath: String, val suggestedName: String) : ConversationListUiEvent
    data class OfferRefusedSave(val refused: AlbumSaveResult.Refused) : ConversationListUiEvent
    /** Already saved, at [location] (a folder name or a path). */
    data class FileSaved(val location: String) : ConversationListUiEvent
    data class OpenUrl(val url: String) : ConversationListUiEvent
    data class OpenReport(val url: String) : ConversationListUiEvent
    data class AskToBlock(val odinId: OdinId) : ConversationListUiEvent
    data object ReportUnavailable : ConversationListUiEvent
    data class OpenSendConnectionRequestDialog(val odinId: OdinId) : ConversationListUiEvent

    /**
     * Bytes have been posted to [CropResultBus] under [requestId]; the screen
     * should navigate to the cropper.
     */
    data class NavigateToCropper(val requestId: kotlin.uuid.Uuid) : ConversationListUiEvent

    /**
     * Bytes have been posted to [DrawResultBus] under [requestId]; the screen
     * should navigate to the draw editor.
     */
    data class NavigateToDrawer(val requestId: kotlin.uuid.Uuid) : ConversationListUiEvent

    /** Open the Live Location map (from tapping a live location bubble's map). */
    data object NavigateToLiveLocationMap : ConversationListUiEvent

    /** Open the full-screen share-location screen for a conversation (attachment sheet → Location). */
    data class NavigateToShareLocation(val conversationId: String) : ConversationListUiEvent

    /** Open the contact book picker for a conversation (attachment sheet → Contact). */
    data class NavigateToShareContact(val conversationId: String) : ConversationListUiEvent

    /** Open the location setup screen (from the "set up location" prompt before a live share). */
    data object NavigateToLocationSetup : ConversationListUiEvent

    data class NavigateToFileShare(val sharer: OdinId?, val circleId: Uuid) : ConversationListUiEvent

    /** The conversation's moments in the Moments viewer, at [momentId]. */
    data class NavigateToMoments(val conversationId: Uuid, val momentIds: List<Uuid>) : ConversationListUiEvent

    /** Hand a received contact card to the contact editor in :homebase-core. */
    data class NavigateToSaveContactCard(
        val descriptor: ContactCardDescriptor,
        val alreadySaved: Boolean,
    ) : ConversationListUiEvent
}

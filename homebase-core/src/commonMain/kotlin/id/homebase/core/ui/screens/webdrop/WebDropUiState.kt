@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.webdrop

import id.homebase.core.ui.screens.webdrop.model.DropRow
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import id.homebase.core.ui.screens.webdrop.model.WebDropTtlChoice
import id.homebase.core.webdrop.WebDropIntroContent
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

data class WebDropUiState(
    /** null while the drive mount state is still resolving. */
    val driveActivated: Boolean? = null,
    val setupInitiated: Boolean = false,
    /** WebDrop has no sign-in here: its Set up is what's asked. */
    val needsSetUp: Boolean = false,
    /** Its Set up couldn't start, or its sign-in ended without WebDrop. */
    val signInFailed: Boolean = false,
    val drops: List<DropRow> = emptyList(),
    val isLoaded: Boolean = false,
    val composeOpen: Boolean = false,
    val pickedFiles: List<PickedDropFile> = emptyList(),
    val ttlChoice: WebDropTtlChoice = WebDropTtlChoice.BurnAfterOpen,
    val introExpanded: Boolean = false,
    val recipientName: String = "",
    val conditions: Set<String> = emptySet(),
    val theme: String? = null,
    val viewOnly: Boolean = false,
    val isCreating: Boolean = false,
    /** Set when a drop was just created; the sheet flips to the share step. */
    val createdUrl: String? = null,
    val error: WebDropError? = null,
)

sealed interface WebDropUiAction {
    data object SetupClicked : WebDropUiAction
    /** The Set up banner's: WebDrop's Set up alone, setting nothing else up after it. */
    data object SetUp : WebDropUiAction
    data object OpenCompose : WebDropUiAction
    data object DismissOnboardingClicked : WebDropUiAction
    data class FilesPicked(val files: List<PickedDropFile>) : WebDropUiAction
    data class RemovePickedFile(val path: String) : WebDropUiAction
    data class TtlChosen(val choice: WebDropTtlChoice) : WebDropUiAction
    data object ToggleIntroSection : WebDropUiAction
    data class RecipientNameChanged(val name: String) : WebDropUiAction
    data class ConditionToggled(val id: String) : WebDropUiAction
    data class ThemeChosen(val theme: String?) : WebDropUiAction
    data class ViewOnlyToggled(val enabled: Boolean) : WebDropUiAction
    data object CreateClicked : WebDropUiAction
    data object ComposeDismissed : WebDropUiAction
    data class CopyLinkClicked(val url: String) : WebDropUiAction
    data class ShareClicked(val url: String) : WebDropUiAction
    data class RevokeClicked(val dropId: Uuid) : WebDropUiAction
    data class ClearClicked(val receiptFileId: Uuid) : WebDropUiAction
}

sealed interface WebDropUiEvent {
    data object CloseOnboarding : WebDropUiEvent
    data class ShareLink(val url: String) : WebDropUiEvent
    data class CopyLink(val url: String) : WebDropUiEvent
}

sealed interface WebDropError {
    data object CreateFailed : WebDropError
    data object TooManyFiles : WebDropError

    /** A picked file could not be read back at create time; it has been removed from the pick list. */
    data class SourceUnreadable(val fileName: String) : WebDropError
}

internal data class WebDropCreateRequest(
    val files: List<PickedDropFile>,
    val ttlChoice: WebDropTtlChoice,
    val intro: WebDropIntroContent?,
    val theme: String?,
    val viewOnly: Boolean,
)

internal fun WebDropUiState.toCreateRequest() = WebDropCreateRequest(
    files = pickedFiles,
    ttlChoice = ttlChoice,
    intro = WebDropIntroContent(
        recipientName = recipientName.takeUnless { it.isBlank() },
        conditions = conditions.sorted(),
    ).takeUnless { it.isEmpty() },
    theme = theme,
    viewOnly = viewOnly,
)

/** The theme survives on purpose; a typed name and the view-only choice never do. */
internal fun WebDropUiState.afterComposeDismissed() = copy(
    composeOpen = false, pickedFiles = emptyList(), createdUrl = null,
    isCreating = false, error = null,
    introExpanded = false, recipientName = "", conditions = emptySet(),
    viewOnly = false,
)

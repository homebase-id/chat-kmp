package id.homebase.core.ui.screens.security

import id.homebase.api.client.security.RecoveryInfo
import id.homebase.api.client.security.ShardRequest
import id.homebase.api.common.OdinId
import id.homebase.core.security.Checked
import id.homebase.core.security.SecurityHint
import id.homebase.core.security.hints
import id.homebase.core.security.orNull
import id.homebase.core.util.FailureReason
import kotlin.time.Instant
import kotlin.uuid.Uuid
import org.jetbrains.compose.resources.StringResource

data class SecurityUiState(
    /** Whose owner console the links open; null until it is read. */
    val identity: OdinId? = null,
    val recovery: Checked<RecoveryInfo> = Checked.Checking,
    val requests: Checked<List<ShardRequest>> = Checked.Checking,
    val monthlyReport: Checked<Boolean> = Checked.Checking,
    /** Why a check failed whose earlier answer still shows. */
    val recheckFailure: FailureReason? = null,
    val isChecking: Boolean = false,
    val isSlow: Boolean = false,
    val isChangingMonthlyReport: Boolean = false,
    val rejecting: Set<Uuid> = emptySet(),
) {
    /** The page shows once, whole, instead of growing under the owner's finger as each answer arrives, unless one is slow. */
    val isLoaded: Boolean get() = isSlow || listOf(recovery, requests, monthlyReport).none { it is Checked.Checking }

    val isChanging: Boolean get() = isChangingMonthlyReport || rejecting.isNotEmpty()

    val failure: FailureReason?
        get() = listOf(recovery, requests, monthlyReport).firstNotNullOfOrNull { (it as? Checked.Failed)?.reason } ?: recheckFailure

    fun attention(now: Instant): List<SecurityHint> =
        (recovery.orNull()?.hints(now).orEmpty() + requests.orNull()?.hints().orEmpty()).sorted()
}

sealed interface SecurityUiAction {
    data object CheckAgainClicked : SecurityUiAction
    data class MonthlyReportChanged(val on: Boolean) : SecurityUiAction
    data class RejectClicked(val request: ShardRequest) : SecurityUiAction

    /** The owner went to fix something there, so what the page shows may be old when they return. */
    data object OwnerConsoleOpened : SecurityUiAction
    data object CameBack : SecurityUiAction

    /** On opening, and again on each return in the settings pane, which keeps the view model. */
    data object Shown : SecurityUiAction
}

sealed interface SecurityUiEvent {
    /** [message] takes the reason. */
    data class Failed(val message: StringResource, val reason: FailureReason) : SecurityUiEvent
}

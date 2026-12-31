package id.homebase.core.ui.screens.email

import id.homebase.api.client.mail.MailAppHealth
import id.homebase.api.client.mail.MailDnsPublishResult
import id.homebase.core.util.FailureReason
import id.homebase.api.client.mail.MailAppStatus
import id.homebase.api.client.mail.MailboxStatusResult

/**
 * What the Email setup screen renders from.
 *
 * Two independent facts decide the screen, and both can be unknown at first paint:
 *  - [serverStatus] — does this host run email at all, and how far has setup got. Server-owned.
 *  - [driveActivated] — is the email drive mounted on this device. Drive-owned.
 *
 * Neither is a local flag, deliberately: a device-local "activated" boolean diverges across a
 * user's devices (ADDING_ADDON_APPS.md), and setup progress that lives only on one device cannot
 * survive the app being killed.
 */
data class EmailUiState(
    /** null while the first status call is still in flight. */
    val serverStatus: MailAppStatus? = null,
    val isCheckingServer: Boolean = false,
    val statusError: EmailError? = null,
    /** Read with a status that says email isn't in the plan. */
    val offer: EmailOffer = EmailOffer.Unread,
    /** null while the drive mount state is still resolving. */
    val driveActivated: Boolean? = null,
    /** null until email is on and the mailbox has been asked; a failed ask is `available = false`. */
    val mailboxStatus: MailboxStatusResult? = null,
    /**
     * Whether email actually WORKS, as opposed to how far setup got. Asked when the email home
     * is shown (a recent answer is reused) and on "Check setup again"; null until it answers.
     *
     * [serverStatus] cannot answer this — an identity whose domain has no MX reports as fully
     * configured there while nothing can deliver mail to it.
     */
    val health: MailAppHealth? = null,
    val isCheckingHealth: Boolean = false,
    val healthError: EmailError? = null,
    val isRepairing: Boolean = false,
    /** The last repair's outcome, until a setup check answers what it changed. */
    val repair: MailDnsPublishResult? = null,
    /** The owner console can still repair what the app couldn't. */
    val repairFailed: Boolean = false,
) {
    /** The server answered, and answered no. Nothing to set up here. */
    val serverHasNoEmail: Boolean
        get() = serverStatus?.tenantMailEnabled == false

    /** Waiting on the first answer — show a spinner rather than guessing. */
    val isResolving: Boolean
        get() = serverStatus == null && statusError == null
}

sealed interface EmailUiAction {
    /** "Set it up": Email's own Set up first when it has no sign-in, then the extend-permissions dialog. */
    data object SetupClicked : EmailUiAction

    /** "Dismiss" on onboarding: hide the toolbar icon; Home keeps the entry. */
    data object DismissOnboardingClicked : EmailUiAction

    /** Re-ask the server; used by the retry on the no-email screen. */
    data object RefreshStatusClicked : EmailUiAction

    /** Back on a screen that sends people to their hosting provider: they may have email now. */
    data object CameBack : EmailUiAction

    /** "Check again" where the plan couldn't be read. */
    data object CheckPlanAgainClicked : EmailUiAction

    /** Opens Thunderbird, if this platform knows how. */
    data object OpenMailClientClicked : EmailUiAction

    /** "Check setup again" — asks the server whether email actually works. */
    data object CheckHealthClicked : EmailUiAction

    /** The email home came on screen: check the setup without waiting to be asked. */
    data object HomeShown : EmailUiAction

    data object RepairClicked : EmailUiAction

    data object MakePrivate : EmailUiAction
    data object SignInAgain : EmailUiAction
}

sealed interface EmailUiEvent {
    data object CloseOnboarding : EmailUiEvent

    /** Thunderbird could not be launched — almost always because it is not installed. */
    data class MailClientUnavailable(val displayName: String) : EmailUiEvent

    /** "Check again" got no answer, and the screen stays as it was. */
    data object ServerUnreachable : EmailUiEvent

    data class OpenOwnerConsole(val url: String) : EmailUiEvent

    data class RepairFailed(val reason: FailureReason) : EmailUiEvent
}

sealed interface EmailError {
    /** The status call failed. Distinct from "the server says it has no email". */
    data object StatusUnavailable : EmailError

    /**
     * The health check failed. Deliberately its own case: "we could not check" must never
     * render as "your email is fine", which is what reusing a null health would do.
     */
    data object HealthUnavailable : EmailError
}

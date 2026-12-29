package id.homebase.core.ui.screens.email

import id.homebase.api.client.mail.MailAppStatus
import kotlin.time.Instant

/** What the identity's hosting plan says about email. */
internal sealed interface EmailPlan {
    data object Included : EmailPlan

    /** Not in the plan, and no mailbox. */
    data object NotIncluded : EmailPlan

    /** Had a mailbox when the plan stopped including email; it receives until [endsAt]. */
    data class Lost(val endsAt: Instant) : EmailPlan
}

internal sealed interface EmailLostNotice {
    data class StillReceiving(val until: Instant) : EmailLostNotice
    data object Off : EmailLostNotice
}

internal fun MailAppStatus?.emailPlan(): EmailPlan = when {
    this == null || emailAllowed != false -> EmailPlan.Included
    !mailboxProvisioned -> EmailPlan.NotIncluded
    // Without an end the server refuses nothing yet.
    else -> emailEndsAt?.let { EmailPlan.Lost(Instant.fromEpochMilliseconds(it)) } ?: EmailPlan.Included
}

internal fun EmailPlan.notice(now: Instant): EmailLostNotice? = when (this) {
    is EmailPlan.Lost -> if (now < endsAt) EmailLostNotice.StillReceiving(endsAt) else EmailLostNotice.Off
    else -> null
}

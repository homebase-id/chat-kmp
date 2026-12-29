package id.homebase.core.ui.screens.email

import id.homebase.api.client.mail.MailAppStatus
import id.homebase.api.client.storage.HostingProvider
import kotlin.time.Instant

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

/** What someone without email in their plan can do about it. */
sealed interface EmailOffer {
    /** Verify or upgrade with the [provider], which has a page for it. */
    data class Provider(val provider: HostingProvider) : EmailOffer

    /** No provider: whoever runs the server decides. */
    data object AskHost : EmailOffer

    /** The plan couldn't be read, so neither can be said. */
    data object Unread : EmailOffer
}

internal fun MailAppStatus?.emailPlan(): EmailPlan = when {
    this == null || !tenantMailEnabled || emailAllowed != false -> EmailPlan.Included
    !mailboxProvisioned -> EmailPlan.NotIncluded
    // Without an end the server refuses nothing yet.
    else -> emailEndsAt?.let { EmailPlan.Lost(Instant.fromEpochMilliseconds(it)) } ?: EmailPlan.Included
}

internal fun EmailPlan.notice(now: Instant): EmailLostNotice? = when (this) {
    is EmailPlan.Lost -> if (now < endsAt) EmailLostNotice.StillReceiving(endsAt) else EmailLostNotice.Off
    else -> null
}

package id.homebase.core.ui.screens.email

import androidx.compose.runtime.Composable
import id.homebase.api.client.mail.MailAppHealth
import id.homebase.api.client.mail.MailAppStatus
import id.homebase.api.client.mail.MailHealthSeverity
import id.homebase.api.client.mail.MailboxStatusResult
import id.homebase.api.client.storage.HostingProvider
import id.homebase.core.ui.screens.email.components.EmailHomeContent
import id.homebase.core.ui.screens.email.components.EmailPlanNotice
import kotlin.time.Instant

internal val raven = EmailOffer.Provider(HostingProvider("Raven Hosting", "https://invites.example.com/upgrade?id=frodo.dotyou.cloud"))
internal val receiving = EmailLostNotice.StillReceiving(Instant.parse("2027-01-28T12:00:00Z"))

@Composable
internal fun LostEmailHome(notice: EmailLostNotice, offer: EmailOffer, activated: Boolean = true) = EmailHomeContent(
    status = MailAppStatus(tenantMailEnabled = true, mailboxProvisioned = true, activated = activated, primaryEmailAddress = "mail@frodo.dotyou.cloud"),
    mailbox = MailboxStatusResult(available = true, inboxUnread = 3).takeIf { activated },
    onOpenSecrets = {}, onOpenThunderbirdSetup = {}, onRefresh = {}, onOpenMailClient = {}, isRefreshing = false,
    health = MailAppHealth(tenantMailEnabled = true, activated = true, severity = MailHealthSeverity.Ok),
    isCheckingHealth = false, healthUnavailable = false, onCheckHealth = {}, onCopy = {}, isRepairing = false, repair = null, onRepair = {}, repairFailed = false, onOpenOwnerConsole = {},
    isOff = notice == EmailLostNotice.Off,
    notice = { EmailPlanNotice(notice, offer, false, {}, {}) },
)

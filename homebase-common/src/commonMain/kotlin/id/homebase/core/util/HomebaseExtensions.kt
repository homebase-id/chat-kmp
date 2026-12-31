package id.homebase.core.util

import id.homebase.api.common.OdinId
import io.ktor.http.encodeURLParameter

fun OdinId.buildConnectToIdentityUrl(connectId: OdinId): String {
    return "https://${this.domainName}/owner/connections/${connectId.domainName}/connect"
}

fun OdinId.buildBlockUrl(targetId: OdinId): String {
    return "https://${this.domainName}/owner/connections/${targetId.domainName}/block"
}

/** The owner console's Security → Email tab: the mail DNS records, and the repair button. */
fun OdinId.buildOwnerEmailSettingsUrl(): String {
    return "https://${this.domainName}/owner/security/email"
}

/** The owner console's Security → DNS tab, where DNSSEC is set up. */
fun OdinId.buildOwnerDnsSettingsUrl(): String {
    return "https://${this.domainName}/owner/security/dns"
}

/** Where in the owner console the owner does what the app only shows. */
enum class OwnerConsolePage(internal val path: String) {
    /** Also where the password, the phrase and the recovery email are verified or changed. */
    SecurityOverview("/owner/security/overview"),
    ChangePassword("/owner/security/change-password"),
    /** The recovery phrase and the trusted people. */
    PasswordRecovery("/owner/security/password-recovery"),
    ReleaseShards("/owner/security/release-shards"),
    /** A password login that repairs a recovery that needs the password once more. */
    LogInAgain("/owner/login?redeal=1&returnUrl=${"/owner/security/overview".encodeURLParameter()}"),
    DeleteAccount("/owner/settings/delete"),
}

fun OdinId.ownerConsoleUrl(page: OwnerConsolePage): String = "https://${this.domainName}${page.path}"

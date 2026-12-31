package id.homebase.core.ui.screens.domain

import id.homebase.api.client.mail.DnsLookupRecordStatus
import id.homebase.api.client.mail.MailDnsRecord
import id.homebase.api.client.security.DnsHealth
import id.homebase.core.security.Checked

data class YourDomainUiState(
    val dns: Checked<DnsHealth> = Checked.Checking,
    val isChecking: Boolean = false,
)

private val MailDnsRecord.works get() = status == DnsLookupRecordStatus.Success

internal val DnsHealth.nameServers: List<MailDnsRecord> get() = records.filter { it.type == "NS" }

/** The domain points at Homebase's name servers, so Homebase writes every record. */
internal val DnsHealth.usesHomebaseServers: Boolean get() = nameServers.isNotEmpty() && nameServers.all { it.works }

/** What the domain must have. ALIAS stands in for A, so it is listed only when it is the one in use. */
internal val DnsHealth.requiredRecords: List<MailDnsRecord>
    get() {
        val a = records.find { it.type == "A" }
        val alias = records.find { it.type == "ALIAS" }
        val apex = if (a?.works != true && alias?.works == true) alias else a
        return listOfNotNull(apex) + records.filter { it.type == "CNAME" }
    }

internal val DnsHealth.brokenRecords: List<MailDnsRecord> get() = requiredRecords.filterNot { it.works }

/** The zone the domain's records live in: its own, or the one it is part of. */
internal val DnsHealth.zone: String
    get() = dnssec.enclosingZone?.takeIf { it.isNotBlank() } ?: records.find { it.type == "A" || it.type == "ALIAS" }?.domain.orEmpty()

internal enum class DnsVerdict { HomebaseServers, HomebaseServersIncomplete, Correct, Broken }

internal val DnsHealth.verdict: DnsVerdict
    get() = when {
        usesHomebaseServers -> if (brokenRecords.isEmpty()) DnsVerdict.HomebaseServers else DnsVerdict.HomebaseServersIncomplete
        brokenRecords.isEmpty() -> DnsVerdict.Correct
        else -> DnsVerdict.Broken
    }

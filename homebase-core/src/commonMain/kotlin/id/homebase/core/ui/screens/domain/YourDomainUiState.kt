package id.homebase.core.ui.screens.domain

import id.homebase.api.client.mail.DnsLookupRecordStatus
import id.homebase.api.client.mail.MailDnsRecord
import id.homebase.api.client.security.DnsHealth
import id.homebase.api.client.security.DnssecStatus
import id.homebase.core.security.Checked
import id.homebase.core.security.lookupFailed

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

/** The zone the domain's records live in: its own, or the one it is part of. Empty when the server couldn't find that one. */
internal val DnsHealth.zone: String
    get() = if (dnssec.status == DnssecStatus.Inherited) dnssec.enclosingZone.orEmpty()
    else records.find { it.type == "A" || it.type == "ALIAS" }?.domain.orEmpty()

/** The label a DNS provider wants, which adds the zone itself: "file.frodo" for file.frodo.example.com in example.com. */
internal fun DnsHealth.nameInZone(record: MailDnsRecord): String = when {
    record.domain == zone -> "@"
    zone.isNotEmpty() && record.domain.endsWith(".$zone") -> record.domain.removeSuffix(".$zone")
    else -> record.domain
}

internal enum class DnsVerdict { NotChecked, HomebaseServers, HomebaseServersIncomplete, Correct, Broken }

internal val DnsHealth.verdict: DnsVerdict
    get() = when {
        lookupFailed -> DnsVerdict.NotChecked
        usesHomebaseServers -> if (brokenRecords.isEmpty()) DnsVerdict.HomebaseServers else DnsVerdict.HomebaseServersIncomplete
        recordsAreValid -> DnsVerdict.Correct
        else -> DnsVerdict.Broken
    }

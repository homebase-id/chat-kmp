package id.homebase.core.ui.screens.domain

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.mail.DnsLookupRecordStatus
import id.homebase.api.client.mail.MailDnsRecord
import id.homebase.api.client.security.DnsHealth
import id.homebase.api.client.security.DnssecHealth
import id.homebase.api.client.security.DnssecStatus
import id.homebase.api.client.security.DsRecord
import id.homebase.api.client.security.OptionalDnsRecordStatus
import id.homebase.core.clipboard.rememberCopyToClipboard
import id.homebase.core.security.Checked
import id.homebase.core.ui.screens.email.components.CopyableLine
import id.homebase.core.ui.screens.email.components.MailDnsRecordRow
import id.homebase.core.ui.screens.email.components.nameInZone
import id.homebase.core.ui.screens.security.PageLoading
import id.homebase.core.ui.screens.settings.SettingsDetailScaffold
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.util.shownText
import id.homebase.core.widget.BusyLabel
import id.homebase.core.widget.SettingsSectionHeader
import id.homebase.resources.MR
import id.homebase.resources.domain_check_again
import id.homebase.resources.domain_check_failed
import id.homebase.resources.domain_checking
import id.homebase.resources.domain_copy_ds
import id.homebase.resources.domain_dns
import id.homebase.resources.domain_dns_broken
import id.homebase.resources.domain_dns_correct
import id.homebase.resources.domain_dns_homebase
import id.homebase.resources.domain_dns_homebase_incomplete
import id.homebase.resources.domain_dns_not_checked
import id.homebase.resources.domain_dnssec
import id.homebase.resources.domain_dnssec_ds_expected
import id.homebase.resources.domain_dnssec_ds_missing
import id.homebase.resources.domain_dnssec_ds_published
import id.homebase.resources.domain_dnssec_enclosing_broken
import id.homebase.resources.domain_dnssec_enclosing_incomplete
import id.homebase.resources.domain_dnssec_inherited
import id.homebase.resources.domain_dnssec_mismatch
import id.homebase.resources.domain_dnssec_not_checked
import id.homebase.resources.domain_dnssec_parent_unsigned
import id.homebase.resources.domain_dnssec_secure
import id.homebase.resources.domain_dnssec_unsigned
import id.homebase.resources.domain_record_optional_elsewhere
import id.homebase.resources.domain_record_optional_not_set
import id.homebase.resources.domain_records
import id.homebase.resources.domain_title
import id.homebase.resources.email_record_at
import org.jetbrains.compose.resources.stringResource

/** Settings > Account > Your domain. Read only: the owner fixes DNS where the domain is managed. */
@Composable
fun YourDomainScreen(viewModel: YourDomainViewModel, onBackClick: () -> Unit) {
    // The settings pane keeps the view model while other pages show.
    LaunchedEffect(viewModel) { viewModel.check() }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    YourDomainUi(
        uiState = uiState,
        onCheckAgain = viewModel::check,
        onCopy = rememberCopyToClipboard(snackbar),
        onBackClick = onBackClick,
        snackbar = snackbar,
    )
}

@Composable
fun YourDomainUi(
    uiState: YourDomainUiState,
    onCheckAgain: () -> Unit,
    onCopy: (String) -> Unit,
    onBackClick: () -> Unit,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    SettingsDetailScaffold(
        title = stringResource(MR.string.domain_title),
        onBack = onBackClick,
        modifier = Modifier.testTag("yourDomainPage"),
        snackbarHost = { SnackbarHost(snackbar) },
    ) {
        if (uiState.dns is Checked.Checking) {
            PageLoading()
            return@SettingsDetailScaffold
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (val dns = uiState.dns) {
                Checked.Checking -> {}
                is Checked.Failed -> StatusLine(Tone.Unknown, stringResource(MR.string.domain_check_failed, dns.reason.shownText()))
                is Checked.Answer -> DomainStatus(dns.value, onCopy)
            }
            uiState.recheckFailure?.let { StatusLine(Tone.Unknown, stringResource(MR.string.domain_check_failed, it.shownText())) }
            TextButton(onClick = onCheckAgain, enabled = !uiState.isChecking, modifier = Modifier.testTag("yourDomainCheckAgain")) {
                BusyLabel(busy = uiState.isChecking, idle = MR.string.domain_check_again, working = MR.string.domain_checking)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun DomainStatus(dns: DnsHealth, onCopy: (String) -> Unit) {
    SettingsSectionHeader(stringResource(MR.string.domain_dns), Modifier.padding(top = 12.dp))
    when (dns.verdict) {
        DnsVerdict.NotChecked -> StatusLine(Tone.Unknown, stringResource(MR.string.domain_dns_not_checked))
        DnsVerdict.HomebaseServers -> StatusLine(Tone.Good, stringResource(MR.string.domain_dns_homebase))
        DnsVerdict.HomebaseServersIncomplete -> StatusLine(Tone.Warning, stringResource(MR.string.domain_dns_homebase_incomplete))
        DnsVerdict.Correct -> StatusLine(Tone.Good, stringResource(MR.string.domain_dns_correct))
        DnsVerdict.Broken -> StatusLine(Tone.Bad, stringResource(MR.string.domain_dns_broken))
    }
    if (dns.verdict != DnsVerdict.NotChecked) dns.brokenRecords.forEach { MailDnsRecordRow(record = it, onCopy = onCopy, copyName = it.nameInZone(dns.zone)) }
    if (!dns.usesHomebaseServers) {
        dns.optionalRecords.forEach { record ->
            when (record.status) {
                OptionalDnsRecordStatus.NotSet -> Note(stringResource(MR.string.domain_record_optional_not_set, record.domain))
                OptionalDnsRecordStatus.PointsElsewhere -> Note(stringResource(MR.string.domain_record_optional_elsewhere, record.domain))
                OptionalDnsRecordStatus.Success, OptionalDnsRecordStatus.Unknown -> {}
            }
        }
    }

    val working = dns.requiredRecords.filter { it.status == DnsLookupRecordStatus.Success } + if (dns.usesHomebaseServers) dns.nameServers else emptyList()
    if (working.isNotEmpty()) {
        SettingsSectionHeader(stringResource(MR.string.domain_records), Modifier.padding(top = 12.dp))
        working.forEach { WorkingRecord(it) }
    }

    SettingsSectionHeader(stringResource(MR.string.domain_dnssec), Modifier.padding(top = 12.dp))
    DnssecStatusBlock(dns.dnssec, dns.zone, onCopy)
}

@Composable
private fun DnssecStatusBlock(dnssec: DnssecHealth, zone: String, onCopy: (String) -> Unit) {
    val enclosing = dnssec.enclosingZone.orEmpty()
    // Nobody answered, which says nothing about the zone.
    val isUnknown = dnssec.lookupFailed || (dnssec.status == DnssecStatus.Inherited && enclosing.isBlank())
    when (if (isUnknown) DnssecStatus.Unknown else dnssec.status) {
        DnssecStatus.Unknown -> StatusLine(Tone.Unknown, stringResource(MR.string.domain_dnssec_not_checked))
        DnssecStatus.Secure -> StatusLine(Tone.Good, stringResource(MR.string.domain_dnssec_secure))
        DnssecStatus.Inherited -> when {
            dnssec.breaksResolution -> StatusLine(Tone.Bad, stringResource(MR.string.domain_dnssec_enclosing_broken, enclosing))
            dnssec.enclosingZoneStatus != null && dnssec.enclosingZoneStatus != DnssecStatus.Secure ->
                StatusLine(Tone.Warning, stringResource(MR.string.domain_dnssec_enclosing_incomplete, enclosing))
            else -> StatusLine(Tone.Good, stringResource(MR.string.domain_dnssec_inherited, enclosing))
        }
        DnssecStatus.ZoneUnsigned -> StatusLine(Tone.Warning, stringResource(MR.string.domain_dnssec_unsigned))
        DnssecStatus.ParentUnsigned -> {
            StatusLine(Tone.Warning, stringResource(MR.string.domain_dnssec_parent_unsigned, zone.substringAfter('.')))
            DsRecords(dnssec.dsToPublish, onCopy)
        }
        DnssecStatus.DsMismatch -> {
            StatusLine(Tone.Bad, stringResource(MR.string.domain_dnssec_mismatch))
            Note(stringResource(MR.string.domain_dnssec_ds_published))
            DsRecords(dnssec.parentDsRecords, onCopy)
            Note(stringResource(MR.string.domain_dnssec_ds_expected))
            DsRecords(dnssec.dsToPublish, onCopy)
        }
        DnssecStatus.DsMissing -> {
            StatusLine(Tone.Warning, stringResource(MR.string.domain_dnssec_ds_missing))
            DsRecords(dnssec.dsToPublish, onCopy)
        }
    }
}

@Composable
private fun DsRecords(records: List<DsRecord>, onCopy: (String) -> Unit) = Column {
    records.forEach { CopyableLine(text = it.text, copyLabel = stringResource(MR.string.domain_copy_ds), onCopy = onCopy, monospace = true) }
}

@Composable
private fun WorkingRecord(record: MailDnsRecord) = Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
    Text(stringResource(MR.string.email_record_at, record.type, record.domain), style = MaterialTheme.typography.bodyMedium)
}

private enum class Tone { Good, Warning, Bad, Unknown }

@Composable
private fun StatusLine(tone: Tone, text: String) = Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    val (icon, tint) = when (tone) {
        Tone.Good -> Icons.Filled.CheckCircle to MaterialTheme.colorScheme.primary
        Tone.Warning -> Icons.Outlined.WarningAmber to HomebaseTheme.extendedColors.warning
        Tone.Bad -> Icons.Outlined.ErrorOutline to MaterialTheme.colorScheme.error
        Tone.Unknown -> Icons.Outlined.Info to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
    Text(text, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

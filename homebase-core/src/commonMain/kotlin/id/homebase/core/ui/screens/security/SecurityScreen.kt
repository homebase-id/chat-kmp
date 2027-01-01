package id.homebase.core.ui.screens.security

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.security.RecoveryInfo
import id.homebase.api.client.security.RecoveryRiskLevel
import id.homebase.api.client.security.ShardRequest
import id.homebase.api.client.security.TrustedPerson
import id.homebase.api.common.OdinId
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.contacts.LocalPeopleNames
import id.homebase.core.contacts.ProvidePeopleNames
import id.homebase.core.security.Checked
import id.homebase.core.security.SecurityHint
import id.homebase.core.security.SecurityHintLevel
import id.homebase.core.security.isRiskCurrent
import id.homebase.core.security.orNull
import id.homebase.core.ui.screens.moments.rememberIsSlow
import id.homebase.core.ui.screens.settings.SettingsDetailScaffold
import id.homebase.core.ui.screens.storage.ErrorCard
import id.homebase.core.util.OwnerConsolePage
import id.homebase.core.util.formatTimeAgo
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.ownerConsoleUrl
import id.homebase.core.util.shownText
import id.homebase.core.util.text
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.widget.BusyLabel
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.core.widget.SettingsSectionHeader
import id.homebase.resources.MR
import id.homebase.resources.security_approve
import id.homebase.resources.security_attention
import id.homebase.resources.security_automatic_recovery
import id.homebase.resources.security_change
import id.homebase.resources.security_change_password
import id.homebase.resources.security_change_password_desc
import id.homebase.resources.security_check_failed
import id.homebase.resources.security_checking
import id.homebase.resources.security_email_missing
import id.homebase.resources.security_email_status
import id.homebase.resources.security_help_others
import id.homebase.resources.security_help_others_count
import id.homebase.resources.security_hint_dnssec
import id.homebase.resources.security_hint_domain
import id.homebase.resources.security_hint_email
import id.homebase.resources.security_hint_email_old
import id.homebase.resources.security_hint_friend
import id.homebase.resources.security_hint_login
import id.homebase.resources.security_hint_login_action
import id.homebase.resources.security_hint_mail
import id.homebase.resources.security_hint_password_old
import id.homebase.resources.security_hint_phrase_not_stored
import id.homebase.resources.security_hint_phrase_old
import id.homebase.resources.security_hint_unrecoverable
import id.homebase.resources.security_last_verified_ago
import id.homebase.resources.security_monthly_report
import id.homebase.resources.security_monthly_report_desc
import id.homebase.resources.security_no_requests
import id.homebase.resources.security_not_checked
import id.homebase.resources.security_not_verified
import id.homebase.resources.security_not_verified_yet
import id.homebase.resources.security_password
import id.homebase.resources.security_person_invalid
import id.homebase.resources.security_person_no_answer
import id.homebase.resources.security_person_not_connected
import id.homebase.resources.security_person_ready
import id.homebase.resources.security_phrase_not_stored
import id.homebase.resources.security_recovery
import id.homebase.resources.security_recovery_email
import id.homebase.resources.security_recovery_not_set_up
import id.homebase.resources.security_recovery_phrase
import id.homebase.resources.security_reject
import id.homebase.resources.security_rejecting
import id.homebase.resources.security_request_sent
import id.homebase.resources.security_risk_checked
import id.homebase.resources.security_risk_critical
import id.homebase.resources.security_risk_high
import id.homebase.resources.security_risk_low
import id.homebase.resources.security_risk_moderate
import id.homebase.resources.security_risk_unknown
import id.homebase.resources.security_set_up_or_change
import id.homebase.resources.security_show_or_verify
import id.homebase.resources.security_title
import id.homebase.resources.security_trusted_people
import id.homebase.resources.security_try_again
import id.homebase.resources.security_verified_ago
import id.homebase.resources.security_verify
import id.homebase.resources.settings_open_owner_console
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Settings > Security. [helpOthers] opens it at the friends' requests, which is where that notification leads. */
@Composable
fun SecurityScreen(viewModel: SecurityViewModel, onBackClick: () -> Unit, helpOthers: Boolean = false) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is SecurityUiEvent.Failed -> snackbar.showSnackbar(TranslationUtil.getString(event.message, event.reason.text()))
            }
        }
    }
    LaunchedEffect(viewModel) { viewModel.onAction(SecurityUiAction.Shown) }
    LifecycleResumeEffect(viewModel) {
        viewModel.onAction(SecurityUiAction.CameBack)
        onPauseOrDispose {}
    }

    ProvidePeopleNames {
        SecurityUi(
            uiState = uiState,
            onAction = viewModel::onAction,
            // In the tap itself: a browser blocks a window opened later.
            onOpenPage = { page ->
                uiState.identity?.let {
                    viewModel.onAction(SecurityUiAction.OwnerConsoleOpened)
                    uriHandler.openUrl(it.ownerConsoleUrl(page))
                }
            },
            onBackClick = onBackClick,
            helpOthers = helpOthers,
            snackbar = snackbar,
        )
    }
}

@Composable
fun SecurityUi(
    uiState: SecurityUiState,
    onAction: (SecurityUiAction) -> Unit,
    onOpenPage: (OwnerConsolePage) -> Unit,
    onBackClick: () -> Unit,
    helpOthers: Boolean = false,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    val helpSection = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    if (helpOthers) {
        val state by rememberUpdatedState(uiState)
        LaunchedEffect(Unit) {
            snapshotFlow { state.isLoaded }.first { it }
            withFrameNanos {}
            helpSection.bringIntoView()
        }
    }

    SettingsDetailScaffold(
        title = stringResource(MR.string.security_title),
        onBack = onBackClick,
        modifier = Modifier.testTag("securityPage"),
        snackbarHost = { SnackbarHost(snackbar) },
    ) {
        if (!uiState.isLoaded) {
            PageLoading()
            return@SettingsDetailScaffold
        }
        Shown(uiState.failure != null, animated = !helpOthers) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                ErrorCard(title = stringResource(MR.string.security_check_failed), body = uiState.failure?.shownText().orEmpty())
                TextButton(
                    onClick = { onAction(SecurityUiAction.CheckAgainClicked) },
                    enabled = !uiState.isChecking,
                    modifier = Modifier.testTag("securityCheckAgain"),
                ) {
                    BusyLabel(busy = uiState.isChecking, idle = MR.string.security_try_again, working = MR.string.security_checking)
                }
            }
        }

        val attention = remember(uiState) { uiState.attention(Clock.System.now()) }
        Shown(attention.isNotEmpty(), animated = !helpOthers) {
            Column {
                Header(MR.string.security_attention)
                attention.forEach { hint ->
                    AttentionRow(
                        hint = hint,
                        onOpenPage = onOpenPage,
                        onShowRequests = { scope.launch { helpSection.bringIntoView() } },
                    )
                }
            }
        }

        PasswordSection(uiState.recovery, onOpenPage)
        RecoverySection(uiState, onAction, onOpenPage)
        HelpOthersSection(uiState, onAction, onOpenPage, Modifier.bringIntoViewRequester(helpSection))
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun PasswordSection(recovery: Checked<RecoveryInfo>, onOpenPage: (OwnerConsolePage) -> Unit) {
    Header(MR.string.security_password)
    LinkRow(
        tag = "securityVerifyPassword",
        icon = Icons.Outlined.VerifiedUser,
        title = MR.string.security_password,
        supporting = recovery.text { lastVerified(it.status.passwordLastVerified) },
        verb = MR.string.security_verify,
        onClick = { onOpenPage(OwnerConsolePage.SecurityOverview) },
    )
    LinkRow(
        tag = "securityChangePassword",
        icon = Icons.Outlined.Password,
        title = MR.string.security_change_password,
        supporting = stringResource(MR.string.security_change_password_desc),
        verb = null,
        onClick = { onOpenPage(OwnerConsolePage.ChangePassword) },
    )
}

@Composable
private fun RecoverySection(uiState: SecurityUiState, onAction: (SecurityUiAction) -> Unit, onOpenPage: (OwnerConsolePage) -> Unit) {
    val recovery = uiState.recovery
    Header(MR.string.security_recovery)
    LinkRow(
        tag = "securityRecoveryEmail",
        icon = Icons.Outlined.MailOutline,
        title = MR.string.security_recovery_email,
        supporting = recovery.text { emailStatus(it) },
        verb = MR.string.security_change,
        onClick = { onOpenPage(OwnerConsolePage.SecurityOverview) },
    )
    LinkRow(
        tag = "securityRecoveryPhrase",
        icon = Icons.Outlined.Key,
        title = MR.string.security_recovery_phrase,
        supporting = recovery.text {
            if (it.hasRecoveryKeyBeenViewed) lastVerified(it.status.recoveryKeyLastVerified)
            else stringResource(MR.string.security_phrase_not_stored)
        },
        verb = MR.string.security_show_or_verify,
        onClick = { onOpenPage(OwnerConsolePage.PasswordRecovery) },
    )
    LinkRow(
        tag = "securityTrustedPeople",
        icon = Icons.Outlined.Groups,
        title = MR.string.security_trusted_people,
        supporting = recovery.text { riskStatus(it) },
        verb = MR.string.security_set_up_or_change,
        onClick = { onOpenPage(OwnerConsolePage.PasswordRecovery) },
    )
    recovery.orNull()?.let { info -> info.recoveryRisk?.players?.forEach { TrustedPersonRow(it, isChecked = info.isRiskCurrent) } }
    SettingsRow(
        modifier = Modifier.testTag("securityMonthlyReport"),
        icon = Icons.Outlined.MarkEmailRead,
        title = stringResource(MR.string.security_monthly_report),
        supportingText = uiState.monthlyReport.text { stringResource(MR.string.security_monthly_report_desc) },
        action = SettingsRowAction.Toggle(
            checked = uiState.monthlyReport.orNull() == true,
            enabled = uiState.monthlyReport.orNull() != null && !uiState.isChangingMonthlyReport,
            onCheckedChange = { onAction(SecurityUiAction.MonthlyReportChanged(it)) },
        ),
    )
}

@Composable
private fun HelpOthersSection(
    uiState: SecurityUiState,
    onAction: (SecurityUiAction) -> Unit,
    onOpenPage: (OwnerConsolePage) -> Unit,
    modifier: Modifier,
) {
    val requests = uiState.requests.orNull().orEmpty()
    Column(modifier.fillMaxWidth().testTag("securityHelpOthers")) {
        SettingsSectionHeader(
            title = if (requests.isEmpty()) stringResource(MR.string.security_help_others)
            else stringResource(MR.string.security_help_others_count, requests.size.toString()),
            modifier = HeaderPadding,
        )
        if (requests.isEmpty()) {
            Text(
                text = uiState.requests.text { stringResource(MR.string.security_no_requests) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (uiState.requests is Checked.Failed) {
            TextButton(
                onClick = { onOpenPage(OwnerConsolePage.ReleaseShards) },
                modifier = Modifier.padding(horizontal = 16.dp).testTag("securityOpenRequests"),
            ) {
                Text(stringResource(MR.string.settings_open_owner_console))
            }
        }
        requests.forEach { request ->
            RequestRow(
                request = request,
                rejecting = request.shardId in uiState.rejecting,
                onReject = { onAction(SecurityUiAction.RejectClicked(request)) },
                onApprove = { onOpenPage(OwnerConsolePage.ReleaseShards) },
            )
        }
    }
}

@Composable
private fun RequestRow(request: ShardRequest, rejecting: Boolean, onReject: () -> Unit, onApprove: () -> Unit) {
    PersonRow(
        odinId = request.dealer,
        line = stringResource(MR.string.security_request_sent, formatTimeAgo(Instant.fromEpochMilliseconds(request.created))),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 72.dp, end = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(onClick = onReject, enabled = !rejecting, modifier = Modifier.testTag("securityReject")) {
            BusyLabel(busy = rejecting, idle = MR.string.security_reject, working = MR.string.security_rejecting)
        }
        Button(onClick = onApprove, enabled = !rejecting, modifier = Modifier.testTag("securityApprove")) {
            Text(stringResource(MR.string.security_approve))
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.padding(start = 8.dp).size(18.dp))
        }
    }
}

@Composable
private fun TrustedPersonRow(person: TrustedPerson, isChecked: Boolean) {
    val line = when {
        !isChecked -> MR.string.security_not_verified_yet
        person.isMissing -> MR.string.security_person_no_answer
        person.isConnected == false -> MR.string.security_person_not_connected
        person.isValid -> MR.string.security_person_ready
        else -> MR.string.security_person_invalid
    }
    PersonRow(
        odinId = person.player.odinId,
        line = stringResource(line),
        isProblem = isChecked && line != MR.string.security_person_ready,
    )
}

@Composable
private fun PersonRow(odinId: OdinId, line: String, isProblem: Boolean = false) {
    val name = LocalPeopleNames.current[odinId]
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IdentityAvatar(odinId = odinId, options = AvatarOptions(size = 40.dp), displayName = name)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AttentionRow(hint: SecurityHint, onOpenPage: (OwnerConsolePage) -> Unit, onShowRequests: () -> Unit) {
    val page = when (hint) {
        SecurityHint.FriendWaiting -> null
        SecurityHint.RecoveryNeedsLogin -> OwnerConsolePage.LogInAgain
        SecurityHint.RecoveryNotPossible, SecurityHint.RecoveryNotSetUp, SecurityHint.PhraseNeverStored -> OwnerConsolePage.PasswordRecovery
        SecurityHint.RecoveryEmailNotVerified, SecurityHint.PasswordOld, SecurityHint.PhraseOld, SecurityHint.RecoveryEmailOld ->
            OwnerConsolePage.SecurityOverview
        // Shown on their own pages.
        SecurityHint.DomainBroken, SecurityHint.DnssecIncomplete, SecurityHint.EmailBroken -> return
    }
    val isCard = hint.level == SecurityHintLevel.Card
    SettingsRow(
        modifier = Modifier.testTag("securityAttention${hint.name}"),
        icon = if (isCard) Icons.Outlined.ErrorOutline else Icons.Outlined.WarningAmber,
        title = stringResource(hint.text),
        supportingText = if (hint == SecurityHint.RecoveryNeedsLogin) stringResource(MR.string.security_hint_login_action) else null,
        isDestructive = isCard,
        action = if (page == null) SettingsRowAction.Navigate(onShowRequests) else SettingsRowAction.External { onOpenPage(page) },
    )
}

internal val SecurityHint.text: StringResource
    get() = when (this) {
        SecurityHint.FriendWaiting -> MR.string.security_hint_friend
        SecurityHint.RecoveryNeedsLogin -> MR.string.security_hint_login
        SecurityHint.RecoveryNotPossible -> MR.string.security_hint_unrecoverable
        SecurityHint.RecoveryEmailNotVerified -> MR.string.security_hint_email
        SecurityHint.RecoveryNotSetUp -> MR.string.security_recovery_not_set_up
        SecurityHint.PhraseNeverStored -> MR.string.security_hint_phrase_not_stored
        SecurityHint.PasswordOld -> MR.string.security_hint_password_old
        SecurityHint.PhraseOld -> MR.string.security_hint_phrase_old
        SecurityHint.RecoveryEmailOld -> MR.string.security_hint_email_old
        SecurityHint.DomainBroken -> MR.string.security_hint_domain
        SecurityHint.DnssecIncomplete -> MR.string.security_hint_dnssec
        SecurityHint.EmailBroken -> MR.string.security_hint_mail
    }

@Composable
private fun LinkRow(
    tag: String,
    icon: ImageVector,
    title: StringResource,
    supporting: String,
    verb: StringResource?,
    onClick: () -> Unit,
) = SettingsRow(
    modifier = Modifier.testTag(tag),
    icon = icon,
    title = stringResource(title),
    supportingText = supporting,
    status = verb?.let { { Text(stringResource(it), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) } },
    action = SettingsRowAction.External(onClick),
)

@Composable
private fun <T> Checked<T>.text(answer: @Composable (T) -> String): String = when (this) {
    Checked.Checking -> stringResource(MR.string.security_checking)
    is Checked.Failed -> stringResource(MR.string.security_not_checked)
    is Checked.Answer -> answer(value)
}

@Composable
private fun lastVerified(ms: Long): String =
    if (ms <= 0) stringResource(MR.string.security_not_verified_yet)
    else stringResource(MR.string.security_last_verified_ago, formatTimeAgo(Instant.fromEpochMilliseconds(ms)))

@Composable
private fun emailStatus(info: RecoveryInfo): String {
    val email = info.email?.takeIf { it.isNotBlank() } ?: return stringResource(MR.string.security_email_missing)
    val verified = info.emailLastVerified?.takeIf { it > 0 }
        ?.let { stringResource(MR.string.security_verified_ago, formatTimeAgo(Instant.fromEpochMilliseconds(it))) }
        ?: stringResource(MR.string.security_not_verified)
    return stringResource(MR.string.security_email_status, email, verified)
}

@Composable
private fun riskStatus(info: RecoveryInfo): String {
    if (!info.isConfigured) return stringResource(MR.string.security_recovery_not_set_up)
    val risk = info.recoveryRisk.takeIf { info.isRiskCurrent }
    return listOfNotNull(
        stringResource(
            when (risk?.riskLevel) {
                RecoveryRiskLevel.Low -> MR.string.security_risk_low
                RecoveryRiskLevel.Moderate -> MR.string.security_risk_moderate
                RecoveryRiskLevel.High -> MR.string.security_risk_high
                RecoveryRiskLevel.Critical -> MR.string.security_risk_critical
                RecoveryRiskLevel.Unknown, null -> MR.string.security_risk_unknown
            },
        ),
        stringResource(MR.string.security_automatic_recovery).takeIf { info.usesAutomaticRecovery },
        risk?.healthLastChecked?.let { stringResource(MR.string.security_risk_checked, formatTimeAgo(Instant.fromEpochMilliseconds(it))) },
    ).joinToString("\n")
}

private val HeaderPadding = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp)

@Composable
private fun Header(title: StringResource) = SettingsSectionHeader(title = stringResource(title), modifier = HeaderPadding)

@Composable
private fun ColumnScope.Shown(visible: Boolean, animated: Boolean, content: @Composable () -> Unit) = AnimatedVisibility(
    visible = visible,
    enter = if (!animated) EnterTransition.None
    else fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) + expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) + shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
) { content() }

/** Stands in for a settings page until its first answers are in. */
@Composable
internal fun PageLoading() = Box(Modifier.fillMaxWidth().padding(top = 96.dp).testTag("pageLoading"), contentAlignment = Alignment.TopCenter) {
    val checking = stringResource(MR.string.security_checking)
    if (rememberIsSlow()) LoadingIndicator(Modifier.size(48.dp).semantics { contentDescription = checking })
}

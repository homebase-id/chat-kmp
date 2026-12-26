package id.homebase.core.ui.screens.email

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.sync.FirstSync
import id.homebase.chat.miniapp.FirstSyncScreen
import id.homebase.core.clipboard.rememberCopyToClipboard
import id.homebase.core.ui.screens.email.components.EmailHomeContent
import id.homebase.core.ui.screens.email.components.EmailNoServerContent
import id.homebase.core.ui.screens.email.onboarding.EmailOnboardingContent
import id.homebase.core.ui.screens.email.setup.EmailSetupContent
import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import id.homebase.core.ui.screens.email.setup.EmailSetupViewModel
import id.homebase.core.ui.screens.privatedrive.PrivateDriveBanners
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.email_checking
import id.homebase.resources.email_label
import id.homebase.resources.email_make_private
import id.homebase.resources.email_no_server_retry
import id.homebase.resources.email_sign_in_again_body
import id.homebase.resources.email_sign_in_again_title
import id.homebase.resources.email_unreachable_body
import id.homebase.resources.email_unreachable_title
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * The add-on's single entry screen. Which body it shows is derived, never stored:
 *
 *  - still asking            -> spinner
 *  - the status call failed  -> retry (NOT "your server has no email" — a different answer)
 *  - server says no email    -> [EmailNoServerContent]
 *  - drive not mounted yet   -> onboarding
 *  - drive mounted           -> setup, which continues in the steps that follow
 *
 * Following Vault, onboarding lives inside this route rather than in one of its own, so the
 * screen swaps declaratively as activation resolves instead of navigating.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmailScreen(
    viewModel: EmailViewModel,
    setupViewModel: EmailSetupViewModel,
    installed: Boolean,
    onNavigateBack: () -> Unit,
    onNavigateToSecrets: () -> Unit,
    onNavigateToThunderbirdSetup: () -> Unit,
) {
    val setUpFailed by viewModel.setUp.failed.collectAsStateWithLifecycle()

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val setupStep by viewModel.setupStep.collectAsStateWithLifecycle()
    val setupState by setupViewModel.uiState.collectAsStateWithLifecycle()
    val gateState by viewModel.gate.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val copyToClipboard = rememberCopyToClipboard(snackbarHostState)
    val uriHandler = getUriHandler()
    val signIn = rememberSignInAgainLauncher(viewModel.setUp)
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is EmailUiEvent.OpenOwnerConsole -> uriHandler.openUrl(event.url)
                // Not inline: showSnackbar suspends until dismissed, holding the next sign-in back past its click.
                EmailUiEvent.CloseOnboarding, is EmailUiEvent.MailClientUnavailable -> Unit
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(MR.string.email_label)) })
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding),
        ) {
            if (installed) {
                PrivateDriveBanners(
                    state = uiState.privateDrive,
                    makePrivateText = MR.string.email_make_private,
                    signInTitle = MR.string.email_sign_in_again_title,
                    signInBody = MR.string.email_sign_in_again_body,
                    signIn = signIn,
                    onMakePrivate = { viewModel.onAction(EmailUiAction.MakePrivate) },
                    onSignInAgain = { viewModel.onAction(EmailUiAction.SignInAgain) },
                )
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val body = emailBody(
                    resolving = uiState.isResolving,
                    statusUnavailable = uiState.statusError != null,
                    noServer = uiState.serverHasNoEmail,
                    installed = installed,
                    step = setupStep,
                    missing = gateState.missing,
                    hookRan = gateState.hookRun != null,
                    firstSync = uiState.firstSync,
                )
                Crossfade(body, animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec()) { shown ->
                    when (shown) {
                        EmailBody.Busy -> EmailBusy()

                        EmailBody.StatusUnavailable -> EmailStatusUnavailable(
                            onRetry = { viewModel.onAction(EmailUiAction.RefreshStatusClicked) },
                        )

                        EmailBody.NoServer -> EmailNoServerContent(
                            onRetry = { viewModel.onAction(EmailUiAction.RefreshStatusClicked) },
                            onClose = onNavigateBack,
                        )

                        EmailBody.Onboarding -> EmailOnboardingContent(
                            onAction = viewModel::onAction,
                            setUpFailed = setUpFailed,
                            signIn = signIn,
                        )

                        EmailBody.Home -> {
                            // On entry: a domain's DNS changes outside the app. The ViewModel
                            // reuses a recent answer.
                            LaunchedEffect(Unit) { viewModel.onAction(EmailUiAction.HomeShown) }
                            EmailHomeContent(
                                status = uiState.serverStatus,
                                mailbox = uiState.mailboxStatus,
                                onOpenSecrets = onNavigateToSecrets,
                                onOpenThunderbirdSetup = onNavigateToThunderbirdSetup,
                                onRefresh = { viewModel.onAction(EmailUiAction.RefreshStatusClicked) },
                                onOpenMailClient = { viewModel.onAction(EmailUiAction.OpenMailClientClicked) },
                                isRefreshing = uiState.isCheckingServer,
                                health = uiState.health,
                                isCheckingHealth = uiState.isCheckingHealth,
                                healthUnavailable = uiState.healthError != null,
                                onCheckHealth = { viewModel.onAction(EmailUiAction.CheckHealthClicked) },
                                onCopy = copyToClipboard,
                                onOpenOwnerConsole = {
                                    viewModel.ownerEmailSettingsUrl()?.let { uriHandler.openUrl(it) }
                                },
                                onOpenOwnerDnsSettings = {
                                    viewModel.ownerDnsSettingsUrl()?.let { uriHandler.openUrl(it) }
                                },
                            )
                        }

                        EmailBody.LoadFailed -> FirstSyncScreen(
                            firstSync = uiState.firstSync,
                            appLabel = MR.string.email_label,
                            onRetry = { viewModel.onAction(EmailUiAction.SyncAgainClicked) },
                        )

                        EmailBody.Setup -> EmailSetupContent(
                            currentStep = setupStep,
                            status = uiState.serverStatus,
                            uiState = setupState,
                            onAction = setupViewModel::onAction,
                            onRun = { mode ->
                                when (emailRun(setupStep, gateState.missing)) {
                                    EmailRun.AskAgain -> viewModel.gate.askAgain()
                                    EmailRun.Reinstall -> viewModel.gate.reinstall()
                                    EmailRun.RunSetup -> setupViewModel.runSetup(
                                        mode = mode,
                                        currentStep = viewModel::currentSetupStep,
                                        refresh = { viewModel.refreshStatusNow() },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

internal enum class EmailBody { Busy, StatusUnavailable, NoServer, Onboarding, LoadFailed, Home, Setup }

internal enum class EmailRun { AskAgain, Reinstall, RunSetup }

// Only the dialog gives the permissions, and a drive its grant doesn't read; a drive dropped after the hook (a 403)
// comes back on the hook again, whose run refreshes the status. The server's steps are the checklist's own.
internal fun emailRun(step: EmailSetupStep, missing: Boolean): EmailRun = when (step) {
    EmailSetupStep.NeedsPermissions -> EmailRun.AskAgain
    EmailSetupStep.NeedsDrive -> if (missing) EmailRun.AskAgain else EmailRun.Reinstall
    else -> EmailRun.RunSetup
}

// Without the permissions or the drive, Run has nothing of its own to do: it asks again when the check found one
// missing, and tries again when the hook ran and left no drive; otherwise the check or the hook is still coming.
// Set-up's own steps wait for the drive's first sync: what's done already may still be on its way.
internal fun emailBody(
    resolving: Boolean,
    statusUnavailable: Boolean,
    noServer: Boolean,
    installed: Boolean,
    step: EmailSetupStep,
    missing: Boolean,
    hookRan: Boolean,
    firstSync: FirstSync = FirstSync.Ended,
): EmailBody = when {
    resolving -> EmailBody.Busy
    statusUnavailable -> EmailBody.StatusUnavailable
    noServer -> EmailBody.NoServer
    !installed -> EmailBody.Onboarding
    step == EmailSetupStep.Complete -> EmailBody.Home
    step != EmailSetupStep.NeedsPermissions && step != EmailSetupStep.NeedsDrive -> when (firstSync) {
        FirstSync.Running -> EmailBody.Busy
        is FirstSync.Failed -> EmailBody.LoadFailed
        FirstSync.Ended, FirstSync.NotMounted -> EmailBody.Setup
    }
    missing -> EmailBody.Setup
    hookRan && step == EmailSetupStep.NeedsDrive -> EmailBody.Setup
    else -> EmailBody.Busy
}

@Composable
private fun EmailBusy() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator()
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(MR.string.email_checking),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The call failed. Deliberately distinct from "this server has no email": telling someone their
 * server lacks a feature because a request timed out would be a lie they might act on.
 */
@Composable
private fun EmailStatusUnavailable(onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(MR.string.email_unreachable_title),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            // Said explicitly, because the two answers look identical from here and only one of
            // them means anything about the server's capabilities.
            text = stringResource(MR.string.email_unreachable_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(16.dp))
        TextButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(MR.string.email_no_server_retry))
        }
    }
}


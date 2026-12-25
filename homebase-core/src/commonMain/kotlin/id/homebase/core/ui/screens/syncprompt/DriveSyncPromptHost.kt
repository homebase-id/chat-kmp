package id.homebase.core.ui.screens.syncprompt

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.sync.SyncPrompt
import id.homebase.core.ui.screens.banner.PromptBanner
import id.homebase.core.ui.screens.banner.TopBannerHost
import id.homebase.core.ui.screens.privatedrive.AppsSignInPrompt
import id.homebase.core.ui.screens.privatedrive.SignInAgainPrompt
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.resources.MR
import id.homebase.resources.action_retry
import id.homebase.resources.drive_sync_app_key_body
import id.homebase.resources.drive_sync_app_sign_in_body
import id.homebase.resources.drive_sync_apps_key_body
import id.homebase.resources.drive_sync_apps_sign_in_body
import id.homebase.resources.drive_sync_free_up_space_body
import id.homebase.resources.drive_sync_free_up_space_title
import id.homebase.resources.drive_sync_sign_in_again_body
import id.homebase.resources.drive_sync_sign_in_again_title
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun DriveSyncPromptHost(viewModel: DriveSyncPromptViewModel = koinViewModel(), content: @Composable () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val signIn = rememberSignInAgainLauncher()
    LaunchedEffect(viewModel, signIn) { viewModel.openSignIn.collect(signIn::open) }

    TopBannerHost(
        // With its apps, so a banner leaving keeps its names while the next state has none.
        value = uiState.prompt?.let { it to if (it == SyncPrompt.SetUp) uiState.appsToSetUp else uiState.appsMissingKey },
        banner = { (prompt, apps), modifier ->
            when (prompt) {
                SyncPrompt.SignInAgain -> if (apps.isNotEmpty()) {
                    val body = if (apps.size == 1) MR.string.drive_sync_app_key_body else MR.string.drive_sync_apps_key_body
                    AppsSignInPrompt(apps, body, uiState.signInFailed, signIn, viewModel::signInAgain, modifier)
                } else SignInAgainPrompt(
                    title = stringResource(MR.string.drive_sync_sign_in_again_title),
                    body = stringResource(MR.string.drive_sync_sign_in_again_body),
                    failed = uiState.signInFailed,
                    signIn = signIn,
                    onSignInAgain = viewModel::signInAgain,
                    modifier = modifier,
                )
                SyncPrompt.SetUp -> {
                    val body = if (apps.size == 1) MR.string.drive_sync_app_sign_in_body else MR.string.drive_sync_apps_sign_in_body
                    AppsSignInPrompt(apps, body, uiState.signInFailed, signIn, viewModel::signInAgain, modifier)
                }
                SyncPrompt.FreeUpSpace -> PromptBanner(
                    icon = Icons.Outlined.Storage,
                    title = stringResource(MR.string.drive_sync_free_up_space_title),
                    body = stringResource(MR.string.drive_sync_free_up_space_body),
                    action = stringResource(MR.string.action_retry),
                    onAction = viewModel::tryAgain,
                    modifier = modifier,
                )
            }
        },
        content = content,
    )
}

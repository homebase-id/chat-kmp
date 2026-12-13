package id.homebase.core.ui.screens.syncprompt

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.sync.SyncPrompt
import id.homebase.api.youauth.HomebaseApp
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.ui.screens.banner.PromptBanner
import id.homebase.core.ui.screens.banner.TopBannerHost
import id.homebase.core.ui.screens.privatedrive.SignInAgainPrompt
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.resources.MR
import id.homebase.resources.action_retry
import id.homebase.resources.app_set_up_button
import id.homebase.resources.drive_sync_app_off_body
import id.homebase.resources.drive_sync_app_off_title
import id.homebase.resources.drive_sync_free_up_space_body
import id.homebase.resources.drive_sync_free_up_space_title
import id.homebase.resources.drive_sync_sign_in_again_body
import id.homebase.resources.drive_sync_sign_in_again_title
import id.homebase.resources.location_label
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun DriveSyncPromptHost(viewModel: DriveSyncPromptViewModel = koinViewModel(), content: @Composable () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val signIn = rememberSignInAgainLauncher()
    LaunchedEffect(viewModel, signIn) { viewModel.openSignIn.collect(signIn::open) }

    TopBannerHost(
        value = uiState.prompt,
        banner = { prompt, modifier ->
            when (prompt) {
                SyncPrompt.SignInAgain -> SignInAgainPrompt(
                    title = stringResource(MR.string.drive_sync_sign_in_again_title),
                    body = stringResource(MR.string.drive_sync_sign_in_again_body),
                    failed = uiState.signInFailed,
                    signIn = signIn,
                    onSignInAgain = viewModel::signInAgain,
                    modifier = modifier,
                )
                SyncPrompt.SetUp -> SignInAgainPrompt(
                    title = stringResource(MR.string.drive_sync_app_off_title, uiState.appsToSetUp.map { it.displayName() }.joinToString(", ")),
                    body = stringResource(MR.string.drive_sync_app_off_body),
                    failed = uiState.signInFailed,
                    signIn = signIn,
                    onSignInAgain = viewModel::signInAgain,
                    modifier = modifier,
                    button = MR.string.app_set_up_button,
                )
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

@Composable
private fun HomebaseApp.displayName(): String = when (this) {
    LOCATION_APP -> stringResource(MR.string.location_label)
    else -> slug.replaceFirstChar { it.uppercase() }
}

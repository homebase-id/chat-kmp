package id.homebase.core.ui.screens.syncprompt

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.sync.SyncPrompt
import id.homebase.core.ui.screens.banner.TopBannerHost
import id.homebase.core.ui.screens.privatedrive.PromptBanner
import id.homebase.core.ui.screens.privatedrive.SignInAgainBanner
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.resources.MR
import id.homebase.resources.action_retry
import id.homebase.resources.drive_sync_free_up_space_body
import id.homebase.resources.drive_sync_free_up_space_title
import id.homebase.resources.drive_sync_sign_in_again_body
import id.homebase.resources.drive_sync_sign_in_again_title
import id.homebase.resources.sign_in_again_failed
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** Puts the drive sync prompt over [content] while the user's own drives need them to sign in again or free up space. */
@Composable
fun DriveSyncPromptHost(viewModel: DriveSyncPromptViewModel = koinViewModel(), content: @Composable () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val signIn = rememberSignInAgainLauncher()
    LaunchedEffect(viewModel, signIn) { viewModel.openSignIn.collect(signIn::open) }
    // The last prompt stays drawn while the banner animates out, so it doesn't go blank.
    val last = remember { mutableStateOf<SyncPrompt?>(null) }
    val prompt = uiState.prompt
    if (prompt != null) SideEffect { last.value = prompt }
    val shown = prompt ?: last.value

    TopBannerHost(
        visible = prompt != null,
        banner = { modifier ->
            when (shown) {
                SyncPrompt.SignInAgain -> Column(modifier) {
                    SignInAgainBanner(
                        title = stringResource(MR.string.drive_sync_sign_in_again_title),
                        body = stringResource(MR.string.drive_sync_sign_in_again_body),
                        blocked = signIn.blockedUrl != null,
                        onSignIn = { signIn.blockedUrl?.let(signIn::open) ?: viewModel.signInAgain() },
                    )
                    if (uiState.signInFailed) {
                        Text(
                            stringResource(MR.string.sign_in_again_failed),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
                SyncPrompt.FreeUpSpace -> PromptBanner(
                    icon = Icons.Outlined.Storage,
                    title = stringResource(MR.string.drive_sync_free_up_space_title),
                    body = stringResource(MR.string.drive_sync_free_up_space_body),
                    action = stringResource(MR.string.action_retry),
                    onAction = viewModel::tryAgain,
                    modifier = modifier,
                )
                null -> Unit
            }
        },
        content = content,
    )
}

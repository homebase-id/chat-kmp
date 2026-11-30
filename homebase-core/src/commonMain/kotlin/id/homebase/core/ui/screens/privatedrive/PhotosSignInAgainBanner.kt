package id.homebase.core.ui.screens.privatedrive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.resources.MR
import id.homebase.resources.photobase_sign_in_again_body
import id.homebase.resources.photobase_sign_in_again_title
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** The Photos status screen's "sign in again" banner, shown while this device has no key for the private Photos drive. */
@Composable
fun PhotosSignInAgainBanner(viewModel: PhotosSignInAgainViewModel = koinViewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val signIn = rememberSignInAgainLauncher()
    LaunchedEffect(viewModel, signIn) { viewModel.openSignIn.collect(signIn::open) }
    if (!uiState.needsSignIn) return
    SignInAgainPrompt(
        title = stringResource(MR.string.photobase_sign_in_again_title),
        body = stringResource(MR.string.photobase_sign_in_again_body),
        failed = uiState.failed,
        signIn = signIn,
        onSignInAgain = viewModel::signInAgain,
    )
}

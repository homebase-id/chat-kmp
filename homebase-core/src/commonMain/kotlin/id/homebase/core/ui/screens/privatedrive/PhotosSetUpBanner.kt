package id.homebase.core.ui.screens.privatedrive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.config.PHOTOS_MINI_APP
import id.homebase.core.ui.screens.settings.PhotosSetUpViewModel
import id.homebase.resources.MR
import id.homebase.resources.photobase_sign_in_again_body
import id.homebase.resources.photobase_sign_in_again_title
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** The Photos status screen's Set up while Photos has no sign-in here, or its sign-in again while that lacks the drive's key. */
@Composable
fun PhotosSetUpBanner(viewModel: PhotosSetUpViewModel = koinViewModel()) {
    val setUp = viewModel.setUp
    val needsSetUp by setUp.needsSetUp.collectAsStateWithLifecycle()
    val keyMissing by viewModel.keyMissing.collectAsStateWithLifecycle()
    val failed by setUp.failed.collectAsStateWithLifecycle()
    val signIn = rememberSignInAgainLauncher(setUp)
    DisposableEffect(setUp) {
        setUp.used()
        onDispose { setUp.closed() }
    }
    when {
        needsSetUp -> AppSetUpPrompt(listOf(PHOTOS_MINI_APP), failed, signIn, onSetUp = setUp::signInAgain)
        keyMissing -> SignInAgainPrompt(
            title = stringResource(MR.string.photobase_sign_in_again_title),
            body = stringResource(MR.string.photobase_sign_in_again_body),
            failed = failed,
            signIn = signIn,
            onSignInAgain = setUp::signInAgain,
        )
    }
}

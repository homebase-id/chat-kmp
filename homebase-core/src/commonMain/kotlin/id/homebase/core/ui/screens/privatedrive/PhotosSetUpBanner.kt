package id.homebase.core.ui.screens.privatedrive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.config.PHOTOS_MINI_APP
import id.homebase.core.ui.screens.settings.PhotosSetUpViewModel
import org.koin.compose.viewmodel.koinViewModel

/** The Photos status screen's Set up, shown while Photos has no sign-in on this device and backup waits for one. */
@Composable
fun PhotosSetUpBanner(viewModel: PhotosSetUpViewModel = koinViewModel()) {
    val setUp = viewModel.setUp
    val needsSetUp by setUp.needsSetUp.collectAsStateWithLifecycle()
    val failed by setUp.failed.collectAsStateWithLifecycle()
    val signIn = rememberSignInAgainLauncher(setUp)
    if (needsSetUp) AppSetUpPrompt(listOf(PHOTOS_MINI_APP), failed, signIn, onSetUp = setUp::signInAgain)
}

package id.homebase.core.ui.screens.privatedrive

import id.homebase.core.session.IdentityScoped
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import id.homebase.api.youauth.AppClients
import id.homebase.core.config.MiniApp
import id.homebase.core.privatedrive.PrivateDriveOptIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/** An app's own screen asking for its Set up while it has no sign-in, installed or not. */
class AppSetUpViewModel(private val app: MiniApp, apps: AppClients, optIn: PrivateDriveOptIn) : ViewModel(), IdentityScoped {
    val needsSetUp: StateFlow<Boolean> = apps.of(app.app.slug).session.needsSetUp

    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private val signIn = SignInAgainAction(optIn, viewModelScope) { _failed.value = it }
    val openSignIn: Flow<String> = signIn.open

    fun setUp() = signIn.start(setUp = listOf(app))
}

@Composable
fun AppSetUpBanner(app: MiniApp, modifier: Modifier = Modifier) {
    val viewModel: AppSetUpViewModel = koinViewModel(key = "app-set-up-${app.app.slug}") { parametersOf(app) }
    val needsSetUp by viewModel.needsSetUp.collectAsStateWithLifecycle()
    val failed by viewModel.failed.collectAsStateWithLifecycle()
    val signIn = rememberSignInAgainLauncher()
    LaunchedEffect(viewModel, signIn) { viewModel.openSignIn.collect(signIn::open) }
    if (needsSetUp) AppSetUpPrompt(listOf(app), failed, signIn, viewModel::setUp, modifier)
}

package id.homebase.core

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import id.homebase.chat.calling.CallChrome
import id.homebase.chat.calling.CallHost
import id.homebase.chat.calling.CallWindowModel
import id.homebase.chat.widget.GhostProbe
import id.homebase.core.diagnostics.DiagnosticsCrashTrigger
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.rememberNavController
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.core.logging.StartupLogger
import id.homebase.core.settings.ThemeState
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.navigation.AppNavHost
import id.homebase.core.ui.navigation.AppViewModel
import id.homebase.core.ui.navigation.Route
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.ui.screens.feed.resolveIsDark
import id.homebase.core.session.IdentityScopeProvider
import id.homebase.core.ui.theme.isDeviceInDarkTheme
import org.koin.compose.koinInject
import androidx.compose.runtime.CompositionLocalProvider
import id.homebase.core.ui.navigation.LocalWindowTopInset
import org.koin.compose.viewmodel.koinViewModel

/** Main application entry point. Sets up theme, and navigation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(
    onNavHostReady: suspend (NavController) -> Unit = {},
    onNavigatorReady: ((Route) -> Unit) -> Unit = {},
    topInset: Dp = 0.dp,
    hostCallOverlay: Boolean = true,
    // False while another activity shows the call, so the app never draws a second call screen.
    showCall: Boolean = true,
) {
    remember { StartupLogger.checkpoint("App() first composition") }
    val navController = rememberNavController()
    val youAuthFlowManager: YouAuthFlowManager = koinInject()
    val crashTrigger: DiagnosticsCrashTrigger = koinInject()
    LaunchedEffect(crashTrigger) { GhostProbe.enabled = crashTrigger.enabled }
    remember { StartupLogger.checkpoint("App() Koin injections done") }

    AppTheme {
        // Resolved OUTSIDE IdentityScopeProvider deliberately. AppViewModel is app-lifetime
        // (it owns credential watching and the auth coordinator, and exists before login), and
        // Koin does not include the scope in a ViewModel's store key — so resolving it inside a
        // scope that comes and goes buys nothing and risks the duplicate-instance problem the
        // comment below describes.
        val appViewModel = koinViewModel<AppViewModel>()
        // Out here too: IdentityScopeProvider rebuilds its content when the scope opens, which would report leaving the app.
        LifecycleResumeEffect(appViewModel) {
            appViewModel.onResumed()
            onPauseOrDispose { appViewModel.onPaused() }
        }
        LifecycleStartEffect(appViewModel) {
            appViewModel.onVisible()
            onStopOrDispose { appViewModel.onHidden() }
        }
        // Everything below resolves from the open identity session, so per-identity services and
        // the ViewModels that consume them are destroyed at logout rather than reset.
        CallChrome(
            callWindow = if (hostCallOverlay) null else koinInject<CallWindowModel>(),
            topInset = topInset,
            callHost = { content -> CallHost(viewModel = koinViewModel(), modifier = Modifier.fillMaxSize(), showCall = showCall, content = content) },
        ) { contentTopInset ->
            IdentityScopeProvider {
                CompositionLocalProvider(LocalWindowTopInset provides topInset) {
                AppNavHost(
                    // koinViewModel(), not koinInject(): the factory resolved outside a ViewModelStore leaks
                    // orphans whose collectors steal events from the single-consumer navigation channel.
                    viewModel = appViewModel,
                    navController = navController,
                    youAuthFlowManager = youAuthFlowManager,
                    topInset = contentTopInset,
                )
                }
            }
        }
        LaunchedEffect(navController) {
            onNavigatorReady { route -> navController.navigate(route) { launchSingleTop = true } }
            onNavHostReady(navController)
        }
    }
}

@Composable
fun CallOnlyApp() {
    AppTheme {
        CallHost(viewModel = koinViewModel(), modifier = Modifier.fillMaxSize()) {}
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val theme = koinInject<UserPreferences>().preferenceState.collectAsStateWithLifecycle().value.theme
    HomebaseTheme(
        darkTheme = resolveIsDark(theme, isDeviceInDarkTheme()),
        followsSystemTheme = theme == ThemeState.System,
        content = content,
    )
}

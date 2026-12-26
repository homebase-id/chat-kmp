package id.homebase.core.ui.screens.location

import id.homebase.core.config.LOCATION_MINI_APP
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.location.LocationAppNeeds
import id.homebase.core.ui.screens.nudge.FloatingNudge
import id.homebase.core.ui.screens.nudge.FloatingNudgeCard
import id.homebase.core.ui.screens.privatedrive.AppSetUpPrompt
import id.homebase.core.ui.screens.privatedrive.SignInAgainPrompt
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.location_app_sign_in_body
import id.homebase.resources.location_app_sign_in_title
import id.homebase.resources.location_label
import id.homebase.resources.location_make_private_action
import id.homebase.resources.location_make_private_body
import id.homebase.resources.location_make_private_later
import id.homebase.resources.location_make_private_title
import id.homebase.resources.settings
import id.homebase.resources.location_settings_needs_set_up
import kotlin.time.Clock
import org.koin.compose.koinInject
import id.homebase.api.client.location.LocationPreviewProvider
import org.jetbrains.compose.resources.stringResource

/** Location home: the map, the people you can locate and the three features. A top-level destination (bottom nav stays visible, no back arrow). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationScreen(
    viewModel: LocationViewModel,
    onOpenEmergency: () -> Unit,
    onOpenHistoryOverview: () -> Unit,
    onOpenLiveSharing: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val granted = viewModel.gate.state.collectAsStateWithLifecycle().value.granted
    val signIn = rememberSignInAgainLauncher()
    val uriHandler = getUriHandler()
    val previewProvider = koinInject<LocationPreviewProvider>()
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is LocationUiEvent.OpenSignIn -> signIn.open(event.url)
                is LocationUiEvent.OpenOwnerConsole -> uriHandler.openUrl(event.url)
                else -> Unit
            }
        }
    }

    LocationPermissionHost(
        viewModel = viewModel,
        uiState = uiState,
        onVisible = {
            viewModel.refresh()
            viewModel.onAction(LocationUiAction.TileHomeVisible)
        },
    ) { _ ->
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(MR.string.location_label)) },
                    actions = {
                        val needsSetUp = uiState.permissionsChecked && !deriveLocationTiles(uiState, Clock.System.now().toEpochMilliseconds()).settingsOn
                        IconButton(onClick = onOpenSettings) {
                            BadgedBox(badge = { if (needsSetUp) Badge() }) {
                                Icon(
                                    Icons.Outlined.Settings,
                                    contentDescription = stringResource(if (needsSetUp) MR.string.location_settings_needs_set_up else MR.string.settings),
                                )
                            }
                        }
                    },
                )
            },
        ) { innerPadding ->
            if (!uiState.appStatusChecked || !uiState.permissionsChecked) {
                Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Scaffold
            }
            LocationTileHomeContent(
                uiState = uiState,
                innerPadding = innerPadding,
                fetchTile = { z, x, y -> previewProvider.getTilePng(z, x, y) },
                prompts = {
                    if (uiState.appNeeds == LocationAppNeeds.SetUp) AppSetUpPrompt(
                        app = LOCATION_MINI_APP,
                        failed = uiState.appSignInFailed,
                        signIn = signIn,
                        onSetUp = { viewModel.onAction(LocationUiAction.SignInAgainClicked) },
                    )
                },
                suggestion = {
                    // Known only after a network read, so it sits below the tiles rather than pushing them down.
                    if (uiState.appNeeds == LocationAppNeeds.SignInAgain) SignInAgainPrompt(
                        title = stringResource(MR.string.location_app_sign_in_title),
                        body = stringResource(MR.string.location_app_sign_in_body),
                        failed = uiState.appSignInFailed,
                        signIn = signIn,
                        onSignInAgain = { viewModel.onAction(LocationUiAction.SignInAgainClicked) },
                    )
                    // Converting before the Location app is signed in and permitted would leave contacts nothing to read.
                    val showMakePrivate = uiState.privateDrive.offerMakePrivate && uiState.appReady && granted && !uiState.makePrivateSnoozed
                    FloatingNudge(visible = showMakePrivate, modifier = Modifier.padding(top = 12.dp)) {
                        FloatingNudgeCard(
                            icon = Icons.Outlined.Lock,
                            title = stringResource(MR.string.location_make_private_title),
                            body = stringResource(MR.string.location_make_private_body),
                            action = stringResource(MR.string.location_make_private_action),
                            later = stringResource(MR.string.location_make_private_later),
                            onAction = { viewModel.onAction(LocationUiAction.MakePrivateClicked) },
                            onLater = { viewModel.onAction(LocationUiAction.MakePrivateLaterClicked) },
                        )
                    }
                },
                onSyncAgain = { viewModel.onAction(LocationUiAction.SyncAgainClicked) },
                onOpenEmergency = onOpenEmergency,
                onOpenHistory = onOpenHistoryOverview,
                onOpenLiveSharing = onOpenLiveSharing,
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

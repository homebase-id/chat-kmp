package id.homebase.core.ui.screens.location

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.location.LocationAppNeeds
import id.homebase.core.ui.screens.banner.PromptBanner
import id.homebase.core.ui.screens.privatedrive.PrivateDriveBanners
import id.homebase.core.ui.screens.privatedrive.SignInAgainPrompt
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.app_set_up_button
import id.homebase.resources.drive_sync_app_off_body
import id.homebase.resources.drive_sync_app_off_title
import id.homebase.resources.location_app_permissions_action
import id.homebase.resources.location_app_permissions_body
import id.homebase.resources.location_app_permissions_title
import id.homebase.resources.location_app_sign_in_body
import id.homebase.resources.location_app_sign_in_title
import id.homebase.resources.location_label
import id.homebase.resources.location_make_private
import id.homebase.resources.location_sign_in_again_body
import id.homebase.resources.location_sign_in_again_title
import org.jetbrains.compose.resources.stringResource

/** Location home: the four tiles. A top-level destination (bottom nav stays visible, no back arrow). */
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
    val signIn = rememberSignInAgainLauncher()
    val uriHandler = getUriHandler()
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
                TopAppBar(title = { Text(stringResource(MR.string.location_label)) })
            },
        ) { innerPadding ->
            LocationTileHomeContent(
                uiState = uiState,
                innerPadding = innerPadding,
                privateDriveBanners = {
                    when {
                        uiState.privateDrive.needsSignIn -> {}
                        uiState.appNeeds == LocationAppNeeds.SetUp -> SignInAgainPrompt(
                            title = stringResource(MR.string.drive_sync_app_off_title, stringResource(MR.string.location_label)),
                            body = stringResource(MR.string.drive_sync_app_off_body),
                            failed = false,
                            signIn = signIn,
                            onSignInAgain = { viewModel.onAction(LocationUiAction.SignInAgainClicked) },
                            button = MR.string.app_set_up_button,
                        )
                        uiState.appNeeds == LocationAppNeeds.SignInAgain -> SignInAgainPrompt(
                            title = stringResource(MR.string.location_app_sign_in_title),
                            body = stringResource(MR.string.location_app_sign_in_body),
                            failed = false,
                            signIn = signIn,
                            onSignInAgain = { viewModel.onAction(LocationUiAction.SignInAgainClicked) },
                        )
                    }
                    if (uiState.appPermissionPage != null) {
                        PromptBanner(
                            icon = Icons.Outlined.Lock,
                            title = stringResource(MR.string.location_app_permissions_title),
                            body = stringResource(MR.string.location_app_permissions_body),
                            action = stringResource(MR.string.location_app_permissions_action),
                            onAction = { viewModel.onAction(LocationUiAction.GrantAppPermissionsClicked) },
                        )
                    }
                    PrivateDriveBanners(
                        // Converting before the Location app is signed in and permitted would leave contacts nothing to read.
                        state = uiState.privateDrive.let { if (!uiState.appReady) it.copy(offerMakePrivate = false) else it },
                        makePrivateText = MR.string.location_make_private,
                        signInTitle = MR.string.location_sign_in_again_title,
                        signInBody = MR.string.location_sign_in_again_body,
                        signIn = signIn,
                        onMakePrivate = { viewModel.onAction(LocationUiAction.MakePrivateClicked) },
                        onSignInAgain = { viewModel.onAction(LocationUiAction.SignInAgainClicked) },
                    )
                },
                onOpenEmergency = onOpenEmergency,
                onOpenHistory = onOpenHistoryOverview,
                onOpenLiveSharing = onOpenLiveSharing,
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

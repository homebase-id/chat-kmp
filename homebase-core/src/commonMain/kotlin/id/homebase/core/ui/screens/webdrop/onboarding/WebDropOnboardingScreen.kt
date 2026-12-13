package id.homebase.core.ui.screens.webdrop.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.ui.screens.webdrop.WebDropUiAction
import id.homebase.core.ui.screens.webdrop.WebDropViewModel
import id.homebase.resources.MR
import id.homebase.resources.sign_in_again_continue
import id.homebase.resources.sign_in_again_failed
import id.homebase.resources.webdrop_label
import id.homebase.resources.webdrop_onboarding_body_1
import id.homebase.resources.webdrop_onboarding_body_2
import id.homebase.resources.webdrop_onboarding_dismiss
import id.homebase.resources.webdrop_onboarding_setup
import id.homebase.resources.webdrop_onboarding_title
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebDropOnboardingScreen(
    viewModel: WebDropViewModel,
) {
    ExtendPermissionDialog(viewModel = viewModel.extendPermissionViewModel)
    // WebDrop's Set up starts from here when it has no sign-in.
    val signIn = rememberSignInAgainLauncher()
    LaunchedEffect(viewModel, signIn) { viewModel.setUp.openSignIn.collect(signIn::open) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(MR.string.webdrop_label)) },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top,
        ) {
            Icon(
                imageVector = Icons.Outlined.Redeem,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(96.dp),
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(MR.string.webdrop_onboarding_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(MR.string.webdrop_onboarding_body_1),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(MR.string.webdrop_onboarding_body_2),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(40.dp))
            FilledTonalButton(
                // A window the browser blocked opens on this fresh press, as the banners' Continue does.
                onClick = { signIn.blockedUrl?.let(signIn::open) ?: viewModel.onAction(WebDropUiAction.SetupClicked) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(if (signIn.blockedUrl != null) MR.string.sign_in_again_continue else MR.string.webdrop_onboarding_setup))
            }
            if (uiState.signInFailed) {
                Text(
                    text = stringResource(MR.string.sign_in_again_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(
                onClick = { viewModel.onAction(WebDropUiAction.DismissOnboardingClicked) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(MR.string.webdrop_onboarding_dismiss))
            }
        }
    }
}

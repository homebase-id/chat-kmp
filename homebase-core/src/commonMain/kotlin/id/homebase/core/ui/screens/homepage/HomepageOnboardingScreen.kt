package id.homebase.core.ui.screens.homepage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import id.homebase.core.ui.screens.privatedrive.AppSetUpButton
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.resources.MR
import id.homebase.resources.homepage_label
import id.homebase.resources.homepage_onboarding_body
import id.homebase.resources.homepage_onboarding_title
import id.homebase.resources.webdrop_onboarding_dismiss
import id.homebase.resources.webdrop_onboarding_setup
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomepageOnboardingScreen(gate: MiniAppGate, setUp: AppSetUp, onDismiss: () -> Unit) {
    val signIn = rememberSignInAgainLauncher(setUp)
    val signInFailed by setUp.failed.collectAsStateWithLifecycle()
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(MR.string.homepage_label)) }) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(padding)
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(Icons.Outlined.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(96.dp))
            Text(stringResource(MR.string.homepage_onboarding_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Text(
                text = stringResource(MR.string.homepage_onboarding_body),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AppSetUpButton(MR.string.webdrop_onboarding_setup, signInFailed, signIn, onSetUp = gate::setUp)
            TextButton(onClick = { gate.dismissed(); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(MR.string.webdrop_onboarding_dismiss))
            }
        }
    }
}

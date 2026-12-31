package id.homebase.core.ui.screens.privatedrive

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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.core.config.MiniApp
import id.homebase.resources.MR
import id.homebase.resources.app_set_up_button
import id.homebase.resources.drive_sync_app_off_body
import id.homebase.resources.drive_sync_app_off_title
import id.homebase.resources.webdrop_onboarding_dismiss
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The set-up screen of an app with none of its own: it's off on this device, and Set up turns it on. [onDismiss] adds Not now. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSetUpScreen(
    app: MiniApp,
    icon: ImageVector,
    setUp: AppSetUp,
    signIn: SignInAgainLauncher,
    gate: MiniAppGate,
    titled: Boolean = true,
    title: String = stringResource(MR.string.drive_sync_app_off_title, stringResource(app.label)),
    body: String = stringResource(MR.string.drive_sync_app_off_body),
    button: StringResource = MR.string.app_set_up_button,
    onDismiss: (() -> Unit)? = null,
) {
    val failed by setUp.failed.collectAsStateWithLifecycle()
    Scaffold(topBar = { if (titled) TopAppBar(title = { Text(stringResource(app.label)) }) }) { innerPadding ->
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
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(96.dp))
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(40.dp))
            AppSetUpButton(button, failed, signIn, onSetUp = gate::setUp)
            if (onDismiss != null) TextButton(onClick = { gate.dismissed(); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(MR.string.webdrop_onboarding_dismiss))
            }
        }
    }
}

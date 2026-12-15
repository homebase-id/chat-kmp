package id.homebase.chat.miniapp

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.core.ui.screens.banner.PromptBanner
import id.homebase.resources.MR
import id.homebase.resources.mini_app_declined_body
import id.homebase.resources.mini_app_declined_title
import id.homebase.resources.mini_app_try_again
import id.homebase.resources.permissions_extend
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * A mini app's screen behind its [gate]: checking, its [setUp] screen, or its [content] with the permission dialog on
 * top while a permission is missing, or after a no a banner offering it. [checkFailed] says what couldn't be checked, by app.
 */
@Composable
fun MiniAppGateHost(
    gate: MiniAppGate,
    checkFailed: StringResource,
    setUp: @Composable () -> Unit,
    onOpenedOwnerConsole: (() -> Unit)? = null,
    content: @Composable (MiniAppGateState) -> Unit,
) {
    val state by gate.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { gate.resumed() }
    ExtendPermissionDialog(viewModel = gate.permissions, onOpenedOwnerConsole = onOpenedOwnerConsole)
    Crossfade(
        targetState = state.step,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    ) { step ->
        when (step) {
            MiniAppStep.Checking -> MiniAppCheckingScreen(failed = state.checkFailed, message = checkFailed, onRetry = gate::retry)
            MiniAppStep.SetUp -> setUp()
            MiniAppStep.Installed -> Box(Modifier.fillMaxSize()) {
                content(state)
                val bottom = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                if (state.checkFailed) {
                    Snackbar(
                        modifier = bottom.padding(16.dp),
                        action = {
                            TextButton(onClick = gate::retry, colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)) {
                                Text(stringResource(MR.string.mini_app_try_again))
                            }
                        },
                    ) { Text(stringResource(checkFailed)) }
                } else if (state.asksAgain) {
                    PromptBanner(
                        icon = Icons.Outlined.Lock,
                        title = stringResource(MR.string.mini_app_declined_title, gate.permissions.appName),
                        body = stringResource(MR.string.mini_app_declined_body),
                        action = stringResource(MR.string.permissions_extend),
                        onAction = gate::retry,
                        modifier = bottom,
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniAppCheckingScreen(failed: Boolean, message: StringResource, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        if (failed) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(message),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onRetry) { Text(stringResource(MR.string.mini_app_try_again)) }
            }
        } else {
            CircularProgressIndicator()
        }
    }
}

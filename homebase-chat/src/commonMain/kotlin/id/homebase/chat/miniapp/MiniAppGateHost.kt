package id.homebase.chat.miniapp

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.widget.ExtendPermissionAlert
import id.homebase.core.util.OpenUrlFailures
import id.homebase.core.util.getUriHandler
import id.homebase.core.ui.screens.banner.PromptBanner
import id.homebase.core.ui.screens.banner.TopBannerHost
import id.homebase.resources.MR
import id.homebase.resources.mini_app_declined_body
import id.homebase.resources.mini_app_declined_title
import id.homebase.resources.mini_app_try_again
import id.homebase.resources.permissions_extend
import id.homebase.resources.login_popup_blocked
import id.homebase.resources.sign_in_again_continue
import id.homebase.resources.sign_in_again_failed
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * A mini app's screen behind its [gate]: checking, its [setUp] screen, or its [content] with the permission dialog on
 * top while a permission is missing, or a banner above it offering it while the dialog doesn't ask. [checkFailed] says what
 * couldn't be checked, by app. Of two screens of the app on screen at once, the one opened last asks and prompts.
 * [browser] opens the app's sign-in again.
 */
@Composable
fun MiniAppGateHost(
    gate: MiniAppGate,
    checkFailed: StringResource,
    browser: MiniAppBrowser,
    setUp: @Composable () -> Unit,
    onOpenedOwnerConsole: (() -> Unit)? = null,
    content: @Composable (MiniAppGateState) -> Unit,
) {
    val state by gate.state.collectAsStateWithLifecycle()
    LaunchedEffect(gate) { gate.start() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { gate.resumed() }
    // Two screens of the app on screen at once share one dialog: the one opened last shows it.
    val host = remember { Any() }
    DisposableEffect(gate) {
        gate.hosted(host)
        onDispose { gate.left(host) }
    }
    val prompts = gate.dialogHost.collectAsStateWithLifecycle().value === host
    val missing by gate.permissions.missing.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    missing?.takeIf { prompts && state.asking }?.let {
        ExtendPermissionAlert(
            state = it,
            onExtend = {
                gate.permissions.buildExtendPermissionUrl()?.let { url ->
                    gate.openedOwnerConsole()
                    uriHandler.openUrl(url) {
                        OpenUrlFailures.report()
                        gate.ownerConsoleDidNotOpen()
                    }
                    onOpenedOwnerConsole?.invoke()
                }
            },
            onCancel = gate::decline,
        )
    }
    Crossfade(
        targetState = state.step,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    ) { step ->
        when (step) {
            MiniAppStep.Checking -> MiniAppCheckingScreen(failed = state.checkFailed, message = checkFailed, onRetry = gate::retry)
            MiniAppStep.SetUp -> setUp()
            MiniAppStep.Installed -> TopBannerHost(
                value = when {
                    state.checkFailed -> MiniAppBanner.CheckFailed
                    !prompts -> null
                    browser.blockedUrl != null -> MiniAppBanner.SignInBlocked
                    state.signInFailed -> MiniAppBanner.SignInFailed
                    state.asksAgain -> MiniAppBanner.AsksAgain
                    else -> null
                },
                banner = { banner, modifier ->
                    when (banner) {
                        MiniAppBanner.CheckFailed -> PromptBanner(
                            icon = Icons.Outlined.Warning,
                            title = stringResource(checkFailed),
                            body = null,
                            action = stringResource(MR.string.mini_app_try_again),
                            onAction = gate::retry,
                            modifier = modifier,
                        )
                        MiniAppBanner.SignInFailed -> PromptBanner(
                            icon = Icons.Outlined.Warning,
                            title = stringResource(MR.string.sign_in_again_failed),
                            body = null,
                            action = stringResource(MR.string.mini_app_try_again),
                            onAction = gate::signInAgain,
                            modifier = modifier,
                        )
                        MiniAppBanner.SignInBlocked -> PromptBanner(
                            icon = Icons.Outlined.Warning,
                            title = stringResource(MR.string.login_popup_blocked),
                            body = null,
                            action = stringResource(MR.string.sign_in_again_continue),
                            onAction = { browser.blockedUrl?.let(browser::open) },
                            modifier = modifier,
                        )
                        MiniAppBanner.AsksAgain -> PromptBanner(
                            icon = Icons.Outlined.Lock,
                            title = stringResource(MR.string.mini_app_declined_title, gate.permissions.appName),
                            body = stringResource(MR.string.mini_app_declined_body),
                            action = stringResource(MR.string.permissions_extend),
                            onAction = gate::askAgain,
                            modifier = modifier,
                        )
                    }
                },
            ) { content(state) }
        }
    }
}

private enum class MiniAppBanner { CheckFailed, SignInBlocked, SignInFailed, AsksAgain }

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

/** Opens the app's sign-in window; on the web one the browser blocked waits in [blockedUrl] for a fresh press. */
interface MiniAppBrowser {
    val blockedUrl: String?

    fun open(url: String)
}

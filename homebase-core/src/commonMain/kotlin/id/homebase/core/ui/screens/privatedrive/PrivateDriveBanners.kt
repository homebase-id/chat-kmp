package id.homebase.core.ui.screens.privatedrive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.chat.miniapp.MiniAppBrowser
import id.homebase.core.auth.BrowserLauncher
import id.homebase.core.config.MiniApp
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.privatedrive.PrivateDriveState
import id.homebase.core.ui.auth.rememberAuthBrowserLauncher
import id.homebase.core.ui.screens.banner.PromptBanner
import id.homebase.resources.MR
import id.homebase.resources.app_set_up_button
import id.homebase.resources.drive_sync_app_off_body
import id.homebase.resources.drive_sync_apps_key_body
import id.homebase.resources.drive_sync_app_key_body
import id.homebase.resources.drive_sync_apps_key_title
import id.homebase.resources.drive_sync_app_key_title
import id.homebase.resources.drive_sync_apps_off_body
import id.homebase.resources.drive_sync_app_off_title
import id.homebase.resources.drive_sync_apps_off_title
import id.homebase.resources.sign_in_again_button
import id.homebase.resources.sign_in_again_continue
import id.homebase.resources.sign_in_again_failed
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Opens the sign-in browser; [blockedUrl] is set when the browser blocked the window, so a fresh click can open it. */
@Stable
class SignInAgainLauncher internal constructor(
    private val launch: (String) -> Boolean,
    private val onCallback: (String) -> Unit,
    blocked: MutableState<String?> = mutableStateOf(null),
) : MiniAppBrowser {
    override var blockedUrl by blocked
        private set

    override fun open(url: String) {
        blockedUrl = url.takeIf { !tryOpen(url) }
    }

    /** Whether the window opened; a blocked one isn't kept for the banner's next press. */
    fun tryOpen(url: String): Boolean = launch(url).also { opened ->
        if (opened) BrowserLauncher.onAuthBrowserOpened(url, onCallback)
    }
}

@Composable
fun rememberSignInAgainLauncher(optIn: PrivateDriveOptIn = koinInject()): SignInAgainLauncher {
    val launch = rememberAuthBrowserLauncher()
    // The answer is finished off the screen, which may be gone by then.
    return remember(launch, optIn) { SignInAgainLauncher(launch, optIn::completeSignIn) }
}

/** Both banners a mini-app on a private-capable drive shows below its content, as [state] asks; over a list, with [BottomPrivateDriveBanners]. */
@Composable
fun PrivateDriveBanners(
    state: PrivateDriveState,
    makePrivateText: StringResource,
    signInTitle: StringResource,
    signInBody: StringResource,
    signIn: SignInAgainLauncher,
    onMakePrivate: () -> Unit,
    onSignInAgain: () -> Unit,
) {
    if (state.offerMakePrivate) {
        MakePrivateBanner(text = stringResource(makePrivateText), onClick = onMakePrivate)
    }
    if (state.needsSignIn) {
        SignInAgainPrompt(
            title = stringResource(signInTitle),
            body = stringResource(signInBody),
            failed = false,
            signIn = signIn,
            onSignInAgain = onSignInAgain,
        )
    }
}

// A 56 dp floating button and Scaffold's 16 dp margin.
val FloatingButtonClearance = 72.dp

// Saved with the list's scroll: back at 0 on return, a list at its end would scroll back by the banners' height.
@Composable
fun rememberBannerHeight(): MutableState<Dp> = rememberSaveable(stateSaver = Saver({ it.value }, { it.dp })) { mutableStateOf(0.dp) }

/**
 * Draws [banners] over the bottom of the box, [clearance] above its edge (a floating button's room). They arrive after a
 * read, so taking space would move what's already drawn; [onHeight] gives a list the room to scroll its end clear.
 */
@Composable
fun BoxScope.BottomPrivateDriveBanners(onHeight: (Dp) -> Unit, clearance: Dp = 0.dp, banners: @Composable ColumnScope.() -> Unit) {
    val density = LocalDensity.current
    Column(
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = clearance)
            .onSizeChanged { onHeight(with(density) { it.height.toDp() }) },
        content = banners,
    )
}

@Composable
private fun MakePrivateBanner(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(imageVector = Icons.Outlined.Lock, contentDescription = null)
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The sign-in-again banner, with the line saying it [failed] to start. */
@Composable
fun SignInAgainPrompt(
    title: String,
    body: String,
    failed: Boolean,
    signIn: SignInAgainLauncher,
    onSignInAgain: () -> Unit,
    modifier: Modifier = Modifier,
    button: StringResource = MR.string.sign_in_again_button,
) {
    Column(modifier) {
        PromptBanner(
            icon = Icons.Outlined.Lock,
            title = title,
            body = body,
            action = stringResource(if (signIn.blockedUrl != null) MR.string.sign_in_again_continue else button),
            onAction = { signIn.blockedUrl?.let(signIn::open) ?: onSignInAgain() },
        )
        if (failed) {
            Text(
                stringResource(MR.string.sign_in_again_failed),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

/** An app off on this device, by its name: Set up installs it if it's missing, then signs in. */
@Composable
fun AppSetUpPrompt(apps: List<MiniApp>, failed: Boolean, signIn: SignInAgainLauncher, onSetUp: () -> Unit, modifier: Modifier = Modifier) =
    SignInAgainPrompt(
        title = apps.singleOrNull()?.let { stringResource(MR.string.drive_sync_app_off_title, stringResource(it.label)) }
            ?: stringResource(MR.string.drive_sync_apps_off_title, apps.size),
        body = stringResource(if (apps.size == 1) MR.string.drive_sync_app_off_body else MR.string.drive_sync_apps_off_body),
        failed = failed,
        signIn = signIn,
        onSignInAgain = onSetUp,
        modifier = modifier,
        button = MR.string.app_set_up_button,
    )

/** [apps]' sign-ins lack their private drives' keys: Chat's sign-in again brings every app's. */
@Composable
fun AppKeyPrompt(apps: List<MiniApp>, failed: Boolean, signIn: SignInAgainLauncher, onSignInAgain: () -> Unit, modifier: Modifier = Modifier) =
    SignInAgainPrompt(
        title = apps.singleOrNull()?.let { stringResource(MR.string.drive_sync_app_key_title, stringResource(it.label)) }
            ?: stringResource(MR.string.drive_sync_apps_key_title, apps.size),
        body = stringResource(if (apps.size == 1) MR.string.drive_sync_app_key_body else MR.string.drive_sync_apps_key_body),
        failed = failed,
        signIn = signIn,
        onSignInAgain = onSignInAgain,
        modifier = modifier,
    )

/** A mini-app screen's launcher, opening the sign-ins its [setUp] asks for. */
@Composable
fun rememberSignInAgainLauncher(setUp: AppSetUp, optIn: PrivateDriveOptIn = koinInject()): SignInAgainLauncher {
    val launch = rememberAuthBrowserLauncher()
    // One blocked window per app, whichever of its screens the sign-in reached.
    val signIn = remember(launch, optIn, setUp) { SignInAgainLauncher(launch, optIn::completeSignIn, setUp.blockedUrl) }
    LaunchedEffect(setUp, signIn) { setUp.openSignIn.collect(signIn::open) }
    return signIn
}

/** Onboarding's "Set it up", and its Set up's failure under it. */
@Composable
fun AppSetUpButton(label: StringResource, failed: Boolean, signIn: SignInAgainLauncher, onSetUp: () -> Unit) {
    FilledTonalButton(
        // A window the browser blocked opens on this fresh press, as the banners' Continue does.
        onClick = { signIn.blockedUrl?.let(signIn::open) ?: onSetUp() },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(if (signIn.blockedUrl != null) MR.string.sign_in_again_continue else label))
    }
    if (failed) {
        Text(
            text = stringResource(MR.string.sign_in_again_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
import id.homebase.chat.conversationlist.dialog
import id.homebase.chat.widget.ExtendPermissionAlert
import id.homebase.chat.widget.reasons
import id.homebase.core.util.OpenUrlFailures
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.knownText
import id.homebase.core.ui.screens.banner.PromptBanner
import id.homebase.core.ui.screens.banner.TopBannerHost
import id.homebase.resources.MR
import id.homebase.resources.mini_app_check_failed
import id.homebase.resources.mini_app_declined_body
import id.homebase.resources.mini_app_declined_title
import id.homebase.resources.mini_app_load_failed
import id.homebase.resources.mini_app_try_again
import id.homebase.resources.permissions_extend
import id.homebase.resources.login_popup_blocked
import id.homebase.resources.sign_in_again_button
import id.homebase.resources.sign_in_again_continue
import id.homebase.resources.sign_in_again_failed
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import id.homebase.resources.menu_back
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.automirrored.filled.ArrowBack

/**
 * A mini app's screen behind its [gate]: checking, its [setUp] screen, or its [content] with the permission dialog on
 * top while a permission is missing, or a banner above it offering it while the dialog doesn't ask. [appLabel] names the
 * app in its texts. Of two screens of the app on screen at once, the one opened last asks and prompts. [browser] opens
 * the app's sign-in again. [onBack] leaves a pushed route's checking screen, which has no other way out.
 */
@Composable
fun MiniAppGateHost(
    gate: MiniAppGate,
    appLabel: StringResource,
    browser: MiniAppBrowser,
    setUp: @Composable () -> Unit,
    onBack: (() -> Unit)? = null,
    declinedBody: StringResource? = null,
    content: @Composable (MiniAppGateState) -> Unit,
) {
    val state by gate.state.collectAsStateWithLifecycle()
    val appName = stringResource(appLabel)
    val checkFailed = stringResource(MR.string.mini_app_check_failed, appName)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { gate.resumed() }
    val screens = LocalMiniAppScreens.current
    val entry = checkNotNull(LocalViewModelStoreOwner.current as? NavBackStackEntry) { "A mini app's screen is a navigation destination" }
    val presence = viewModel(key = "MiniAppGatePresence:${gate.hashCode()}") { MiniAppGatePresence(gate, entry.id, screens) }
    // Two screens of the app on screen at once share one dialog: the one opened last shows it.
    val shown = remember { Any() }
    DisposableEffect(presence) {
        presence.shown += shown
        onDispose { presence.shown -= shown }
    }
    val prompts = gate.dialogHost.collectAsStateWithLifecycle().value == entry.id && presence.shown.lastOrNull() === shown
    val verdict by gate.verdict.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    val help = remember(gate) { FirstSyncHelp(gate::signInAgain, asksForAccess = true) }
    verdict.details?.takeIf { prompts && state.asking }?.let { missing ->
        ExtendPermissionAlert(
            state = missing.dialog(gate.grant.config.appName),
            onExtend = {
                missing.buildExtendPermissionUrl().let { url ->
                    gate.openedOwnerConsole()
                    uriHandler.openUrl(url) {
                        OpenUrlFailures.report()
                        gate.ownerConsoleDidNotOpen()
                    }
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
            MiniAppStep.Checking -> MiniAppCheckingScreen(failed = state.checkFailed, message = checkFailed, onRetry = gate::retry, onBack = onBack)
            MiniAppStep.SetUp -> setUp()
            MiniAppStep.Installed -> TopBannerHost(
                value = when {
                    state.checkFailed && state.checkFailure != FailureKind.Network -> MiniAppBanner.CheckFailed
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
                            title = checkFailed,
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
                        MiniAppBanner.AsksAgain -> {
                            val reasons = verdict.details?.dialog(gate.grant.config.appName)?.reasons().orEmpty().map { stringResource(it) }
                            PromptBanner(
                                icon = Icons.Outlined.Lock,
                                title = stringResource(MR.string.mini_app_declined_title, appName),
                                body = declinedBody?.let { stringResource(it) }
                                    ?: reasons.joinToString("\n").ifEmpty { stringResource(MR.string.mini_app_declined_body) },
                                action = stringResource(MR.string.permissions_extend),
                                onAction = gate::askAgain,
                                modifier = modifier,
                            )
                        }
                    }
                },
            ) { CompositionLocalProvider(LocalFirstSyncHelp provides help) { content(state) } }
        }
    }
}

private enum class MiniAppBanner { CheckFailed, SignInBlocked, SignInFailed, AsksAgain }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiniAppCheckingScreen(failed: Boolean, message: String, onRetry: () -> Unit, onBack: (() -> Unit)?) {
    val checking = @Composable { MiniAppChecking(message.takeIf { failed }, MR.string.mini_app_try_again to onRetry) }
    if (onBack == null) return checking()
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(MR.string.menu_back))
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding)) { checking() }
    }
}

/** An app's content, or in its place, while it has [nothing] to show yet, that its first sync runs or failed. */
@Composable
fun AfterFirstSync(firstSync: FirstSync, nothing: Boolean, appLabel: StringResource, onRetry: () -> Unit, content: @Composable () -> Unit) {
    if (nothing && firstSync.unfinished) FirstSyncScreen(firstSync, appLabel, onRetry) else content()
}

@Composable
fun FirstSyncScreen(firstSync: FirstSync, appLabel: StringResource, onRetry: () -> Unit) {
    val failed = firstSync as? FirstSync.Failed
    MiniAppChecking(failed?.text(appLabel), failed?.action(onRetry))
}

/** What a screen can offer when its app's first sync failed: signing in again, and whether a check there asks for the access that's missing. */
class FirstSyncHelp(val signInAgain: () -> Unit, val asksForAccess: Boolean)

val LocalFirstSyncHelp = staticCompositionLocalOf<FirstSyncHelp?> { null }

/** Null where nothing on this screen helps, and the text alone says what does. */
@Composable
fun FirstSync.Failed.action(onRetry: () -> Unit): Pair<StringResource, () -> Unit>? {
    val help = LocalFirstSyncHelp.current
    val tryAgain = MR.string.mini_app_try_again to onRetry
    return when (reason) {
        FailureKind.SessionExpired, FailureKind.NoDriveKey -> help?.let { MR.string.sign_in_again_button to it.signInAgain }
        FailureKind.PermissionDenied -> tryAgain.takeIf { help?.asksForAccess == true }
        FailureKind.StorageFull -> null
        FailureKind.Network, FailureKind.Server, FailureKind.LocalDatabase, FailureKind.Other -> tryAgain
    }
}

@Composable
fun FirstSync.Failed.text(appLabel: StringResource): String =
    reason.knownText?.let { stringResource(it) } ?: stringResource(MR.string.mini_app_load_failed, stringResource(appLabel))

@Composable
private fun MiniAppChecking(failure: String?, action: Pair<StringResource, () -> Unit>?) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        if (failure != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = failure,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.error,
                )
                action?.let { (label, onClick) ->
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = onClick) { Text(stringResource(label)) }
                }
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

/** What says which mini apps' screens are open: see [MiniAppScreens]. */
val LocalMiniAppScreens = staticCompositionLocalOf<MiniAppScreens> { error("No MiniAppScreens around the NavHost") }

/**
 * A mini app's screen is open while its navigation entry is on [navController]'s back stack: a pop or a tab switch
 * saving it leaves it, a rotation, which restores the same entries, doesn't. [gateOf] names the gate of an entry's
 * route; a screen on a route it doesn't name counts once it's drawn. The NavHost goes in [content].
 */
@Composable
fun MiniAppScreens(navController: NavController, gateOf: (NavBackStackEntry) -> MiniAppGate?, content: @Composable () -> Unit) {
    val screens = viewModel { MiniAppScreens() }
    val gates by rememberUpdatedState(gateOf)
    LaunchedEffect(navController, screens) {
        navController.currentBackStack.collect { stack -> screens.onBackStack(stack.map { it.id to gates(it) }) }
    }
    CompositionLocalProvider(LocalMiniAppScreens provides screens, content = content)
}

/** The mini apps' screens, by navigation entry id: each gate hosts its screens on the back stack, and runs while it has one. */
class MiniAppScreens : ViewModel() {
    // Screens drawn on a route no gate is named for.
    private val drawnGates = mutableMapOf<String, MiniAppGate>()
    private val open = mutableMapOf<String, MiniAppGate>()
    private var backStack: List<Pair<String, MiniAppGate?>>? = null

    internal fun drawn(entryId: String, gate: MiniAppGate) {
        drawnGates[entryId] = gate
        update()
    }

    internal fun gone(entryId: String) {
        drawnGates -= entryId
        update()
    }

    fun onBackStack(entries: List<Pair<String, MiniAppGate?>>) {
        // Empty only before the NavHost has set its graph.
        if (entries.isEmpty()) return
        backStack = entries
        update()
    }

    private fun update() {
        val stack = backStack ?: return
        val now = stack.mapNotNull { (id, gate) -> (gate ?: drawnGates[id])?.let { id to it } }.toMap()
        // Arrivals first: a gate one of whose screens stays or arrives never runs out of them on the way.
        for ((id, gate) in now) {
            if (id in open) continue
            open[id] = gate
            gate.hosted(id)
            gate.start()
        }
        for ((id, gate) in open.filterKeys { it !in now }) {
            open -= id
            gate.left(id)
        }
    }

    override fun onCleared() {
        backStack = emptyList()
        drawnGates.clear()
        update()
    }
}

// One per screen of an app on its navigation entry, kept across a rotation.
internal class MiniAppGatePresence(gate: MiniAppGate, private val entryId: String, private val screens: MiniAppScreens) : ViewModel() {
    val shown = mutableStateListOf<Any>()

    init {
        screens.drawn(entryId, gate)
    }

    override fun onCleared() {
        screens.gone(entryId)
    }
}

package id.homebase.core.ui.screens.privatedrive

import androidx.compose.runtime.mutableStateOf
import id.homebase.api.youauth.AppSession
import id.homebase.chat.miniapp.MiniAppSignIn
import id.homebase.core.config.MiniApp
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.privatedrive.SignInPages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/**
 * A mini-app's own screen asking for its Set up: whether it's needed, the sign-in it opens, whether that failed, and
 * the screen's "Set it up", which runs the app's Set up first when it has no sign-in, then carries on.
 */
class AppSetUp internal constructor(
    private val app: MiniApp,
    private val session: AppSession,
    pages: SignInPages,
    appScope: CoroutineScope,
) : MiniAppSignIn {
    constructor(app: MiniApp, session: AppSession, optIn: PrivateDriveOptIn, appScope: CoroutineScope) : this(app, session, optIn as SignInPages, appScope)

    // Its gate's permission check keeps its state on Main.
    private val scope = appScope + Dispatchers.Main.immediate

    /** False also while a locked start hasn't read the stored sign-in yet, when the session doesn't need a Set up. */
    val signedIn: StateFlow<Boolean> = session.signIn.map { it != null }.stateIn(scope, SharingStarted.Eagerly, session.signIn.value != null)

    override val token: StateFlow<String?> = session.signIn

    // A stored sign-in that reading again still didn't bring (unreadable, or its keychain still locked).
    private val unread = MutableStateFlow(false)

    /** No sign-in to wait for: none stored, or one that can't be read; a Set up brings a new one. */
    override val needsSetUp: StateFlow<Boolean> = combine(session.needsSetUp, signedIn, unread) { needs, signedIn, unread -> needs || !signedIn && unread }
        .stateIn(scope, SharingStarted.Eagerly, session.needsSetUp.value)

    private val failure = SignInFailure(session.signIn, scope)

    /** The sign-in window the browser blocked, for whichever of the app's screens offers it again. */
    internal val blockedUrl = mutableStateOf<String?>(null)
    override val failed: StateFlow<Boolean> = failure.failed

    // Each failure, for a screen not behind a gate, which shows them itself: two in a row are two, where [failed] stays true.
    private val _failures = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val failures: SharedFlow<Unit> = _failures.asSharedFlow()

    private val signIn = SignInAgainAction(pages, scope, cancelled = { _onPage.value = false }) { failed ->
        failure.report(failed)
        if (failed) _onPage.value = false
        if (failed) _failures.tryEmit(Unit)
    }

    private val _onPage = MutableStateFlow(false)
    override val onPage: StateFlow<Boolean> = _onPage.asStateFlow()

    /** Collected by the screen showing now; kept until one does. */
    val openSignIn: Flow<String> = signIn.open

    /** The window [openSignIn] asked for opened: one the browser blocked leaves the user on the app's screen. */
    internal fun pageOpened() {
        _onPage.value = true
    }

    /**
     * The user pressed "Set it up" and it hasn't ended: a granted permission check activates the app only then, since
     * a check on the app's own registration is granted whenever it's installed.
     */
    var requested = false
        private set

    private var pressing: Job? = null
    private var signingInAgain: Job? = null
    private var reading: Job? = null

    init {
        // Nothing else reads it again until a press or a screen opening: without this a screen waiting for it would wait for good.
        read()
        scope.launch { signedIn.filter { it }.collect { unread.value = false } }
        scope.launch { session.signIn.filterNotNull().collect { _onPage.value = false } }
    }

    private fun read() {
        reading = scope.launch { if (!session.needsSetUp.value && !session.ready()) unread.value = true }
    }

    /** A keychain locked once may be open now. */
    override fun opened() {
        if (unread.value && reading?.isActive != true) read()
    }

    /** The app's sign-in again: its Set up while it needs one, unless the stored one reads now. */
    override fun signInAgain() {
        if (!needsSetUp.value) return signIn.start()
        signingInAgain = scope.launch { if (!session.ready()) signIn.setUp(app, session) }
    }

    /**
     * "Set it up": the app's Set up first when it has no sign-in (also one a locked start couldn't read yet), whose
     * sign-in presses again; else [action]. A press while the last one still reads the stored sign-in is that press.
     */
    override fun press(action: suspend () -> Unit) {
        if (pressing?.isActive == true) return
        pressing = scope.launch {
            if (!session.ready()) {
                signIn.setUp(app, session) { press(action) }
                return@launch
            }
            requested = true
            action()
        }
    }

    override fun returned() {
        _onPage.value = false
    }

    private var uses = 0

    override fun used() {
        uses++
    }

    override fun closed() {
        uses = (uses - 1).coerceAtLeast(0)
        if (uses > 0) return
        // Either may still be reading the stored sign-in, and would open a page nobody waits for.
        pressing?.cancel()
        signingInAgain?.cancel()
        signIn.stop()
        failure.report(false)
        blockedUrl.value = null
        requested = false
    }

    /** The setup was dismissed, its permission dialog cancelled, or it's done. */
    override fun withdraw() {
        signIn.cancelSetUp()
        requested = false
    }
}

/** A sign-in again that couldn't start, until the next one starts or a sign-in arrives: the app is signed in again then. */
internal class SignInFailure(token: StateFlow<String?>, scope: CoroutineScope) {
    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    init {
        scope.launch { token.filterNotNull().collect { _failed.value = false } }
    }

    fun report(failed: Boolean) {
        _failed.value = failed
    }
}

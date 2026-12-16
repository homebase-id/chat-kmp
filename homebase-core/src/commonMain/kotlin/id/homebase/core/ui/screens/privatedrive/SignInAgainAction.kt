package id.homebase.core.ui.screens.privatedrive

import id.homebase.core.privatedrive.SetUpOutcome
import kotlinx.coroutines.CoroutineStart
import id.homebase.api.youauth.AppSession
import id.homebase.core.config.MiniApp
import id.homebase.core.privatedrive.SignInPages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** A view model's sign-in again: [open] carries the browser URL, [cancelled] a Set up's cancel, and [failed] says whether it couldn't start. */
class SignInAgainAction(
    private val optIn: SignInPages,
    private val scope: CoroutineScope,
    private val cancelled: () -> Unit = {},
    private val failed: (Boolean) -> Unit,
) {
    // Opened by the composition showing now, not one from before a rotation; kept until one collects it.
    private val _open = Channel<String>(Channel.CONFLATED)
    val open: Flow<String> = _open.receiveAsFlow()

    private var starting: Job? = null

    /** A second press while the first is still starting is ignored. */
    fun start() {
        if (starting?.isActive == true || opening) return
        failed(false)
        starting = scope.launch { optIn.signInAgain(open = { _open.send(it) }, failed = { failed(true) }) }
    }

    private var settingUp: Job? = null
    private var opening = false

    /**
     * [app]'s Set up; [then] once it ends with [session] signed in. A press while it's opening is ignored; one after,
     * when the owner page may have been left, starts it over.
     */
    fun setUp(app: MiniApp, session: AppSession, then: () -> Unit = {}) {
        if (opening || starting?.isActive == true) return
        settingUp?.cancel()
        failed(false)
        opening = true
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // A start that failed has said so already.
                var reported = false
                val outcome = optIn.setUp(
                    app, session,
                    open = { opening = false; _open.send(it) },
                    failed = { opening = false; reported = true; failed(true) },
                )
                when (outcome) {
                    SetUpOutcome.SignedIn -> then()
                    SetUpOutcome.Failed -> if (!reported) failed(true)
                    SetUpOutcome.Cancelled -> cancelled()
                }
            } finally {
                // A cancelled earlier one ends after this one started: only its own job clears the guard.
                if (settingUp === job) opening = false
            }
        }
        settingUp = job
        job.start()
    }

    /** Stops waiting for a Set up: its sign-in, should it still end, carries nothing on. */
    fun cancelSetUp() {
        settingUp?.cancel()
    }

    /** Nobody is left to open a page: what's starting is stopped, and a page not opened yet is dropped. */
    fun stop() {
        settingUp?.cancel()
        starting?.cancel()
        _open.tryReceive()
    }
}

package id.homebase.chat.miniapp

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
import id.homebase.api.sync.onceRead
import id.homebase.api.util.compareStringUuId
import id.homebase.api.youauth.MissingPermissionsResult
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.api.youauth.TargetDriveAccessRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/** A mini app's own sign-in, as its gate uses it: whether it needs a Set up, running one before [press]'s action, and taking one back. */
interface MiniAppSignIn {
    val needsSetUp: StateFlow<Boolean>

    /** The sign-in in use, null without one, also while a locked start hasn't read the stored one yet. */
    val token: StateFlow<String?>

    /** The last sign-in again couldn't start; the next one clears it. */
    val failed: StateFlow<Boolean>

    fun press(action: suspend () -> Unit)
    fun withdraw()
    fun signInAgain()

    /** A screen of the app opened: a stored sign-in that couldn't be read is read again. */
    fun opened() {}

    /** A screen that can start a Set up or a sign-in again opened; [closed] when it goes. */
    fun used() {}

    /** One of [used]'s screens went: with the last, a Set up still pending and a sign-in page not opened yet are dropped. */
    fun closed() {}
}

enum class MiniAppStep { Checking, SetUp, Installed }

/** A drive the app mounts on this device once its grant reads it: whether it's mounted now, and whether a 403 has taken it. */
class MiniAppDrive(
    val drive: TargetDrive,
    val mounted: () -> Boolean,
    val denied: Flow<Boolean>,
    val onDevice: suspend () -> Boolean,
    val mount: suspend () -> Unit,
)

data class MiniAppHookRun(val token: String, val count: Int)

/**
 * [installed]: null until the app's own check has answered on its own sign-in; false while it has no sign-in to check
 * with. An installed app missing a permission is still installed: its content shows, with the dialog asking on top.
 */
data class MiniAppGateState(
    val installed: Boolean? = null,
    val granted: Boolean = false,
    /** A verdict on the sign-in in use found a permission missing. */
    val missing: Boolean = false,
    /** Why the last check or set-up failed; a lost connection alone tries again once connected. */
    val checkFailure: FailureKind? = null,
    val declined: Boolean = false,
    /** Gone to the owner console from the dialog, and not back with a fresh verdict yet. */
    val away: Boolean = false,
    val signInFailed: Boolean = false,
    /** The current sign-in's last hook run, null while it isn't installed: a screen that sets itself up with the app reruns its own part on each. */
    val hookRun: MiniAppHookRun? = null,
) {
    val checkFailed: Boolean get() = checkFailure != null

    /** The dialog shows: a permission missing, no no standing, and the user not away in the owner console. */
    val asking: Boolean get() = installed == true && missing && !declined && !away

    /** The dialog doesn't ask now, so the screen offers it; not while the user is in the owner console. */
    val asksAgain: Boolean get() = installed == true && missing && !asking && !away

    val step: MiniAppStep
        get() = when (installed) {
            null -> MiniAppStep.Checking
            false -> MiniAppStep.SetUp
            true -> MiniAppStep.Installed
        }
}

/**
 * A mini app's one gate between its set-up screen and its content, on the app's own sign-in: one per app, shared by
 * every screen of it, on a scope that lives as long as the app does. It checks nothing until a screen [start]s it.
 * Its dialog follows its state ([MiniAppGateState.asking]).
 * [onNotInstalled] runs each time it has no sign-in. Once it's installed and its grant reads [ownDrive] it mounts each of
 * [mounts] the grant reads; again when the whole grant lands or one of them isn't mounted: one run at a time and not
 * inline, so the content doesn't wait on it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MiniAppGate(
    val grant: MiniAppGrant,
    private val signIn: MiniAppSignIn,
    appScope: CoroutineScope,
    /** The drives the app mounts, its own first. */
    private val mounts: List<MiniAppDrive> = emptyList(),
    /** The app's own drive: nothing mounts until the grant reads it, or every device 403s on it. */
    private val ownDrive: TargetDrive? = mounts.firstOrNull()?.drive,
    /** Whether the app's drive is on this device already: a check that can't reach the server opens on what it has. */
    private val onDevice: suspend () -> Boolean = { mounts.firstOrNull()?.onDevice?.invoke() == true },
    private val onNotInstalled: () -> Unit = {},
    /** The first sync of the app's drives, and as it is now. */
    driveSync: Flow<FirstSync> = flowOf(FirstSync.Ended),
    driveSyncNow: FirstSync = FirstSync.Ended,
    /** Reads what the first sync wrote, before [firstSync] says it ended. */
    read: suspend () -> Unit = {},
    private val syncDrives: suspend () -> Unit = {},
) {
    private data class Verdict(
        val token: String?,
        val installed: Boolean?,
        val granted: Boolean = false,
        val missing: Boolean = false,
        val ready: Boolean = false,
        val unmounted: Boolean = false,
        val away: Boolean = false,
        val declined: Boolean = false,
    )

    // The permission check keeps its state on Main.
    private val scope = appScope + Dispatchers.Main.immediate

    private val _state = MutableStateFlow(MiniAppGateState())
    val state: StateFlow<MiniAppGateState> = _state.asStateFlow()

    /** What the app's screens may say while they have nothing to show. */
    val firstSync: StateFlow<FirstSync> = combine(driveSync.onceRead(driveSyncNow, read).flowOn(Dispatchers.Default), _state, ::shown)
        .stateIn(scope, SharingStarted.Eagerly, shown(driveSyncNow, _state.value))

    // While the app is being turned on here, its drive isn't mounted yet.
    private fun shown(driveSync: FirstSync, now: MiniAppGateState): FirstSync = when {
        driveSync != FirstSync.NotMounted -> driveSync
        now.checkFailure != null -> FirstSync.Failed(now.checkFailure)
        now.installed == true && !now.missing -> FirstSync.Running
        else -> FirstSync.Ended
    }

    // The sign-in the user said no to the dialog on: it stands until the sign-in changes or the user asks again.
    private val declinedOn = MutableStateFlow<String?>(null)

    // With the verdict in one combine: a no, a return and the verdict it fetched land together, so the dialog never flashes between.
    private val away = MutableStateFlow(false)

    // The last verdict on the sign-in in use, Unknown until one is checked; one check at a time.
    private val _verdict = MutableStateFlow<PermissionCheckResult>(PermissionCheckResult.Unknown)
    val verdict: StateFlow<PermissionCheckResult> = _verdict.asStateFlow()
    private val checkFailed = MutableStateFlow<FailureKind?>(null)
    private var checking: Job? = null

    private val installing = Mutex()
    private val hookFailed = MutableStateFlow<FailureKind?>(null)
    private var ready = false
    private var opens = 0

    // The checks and hook, while a screen of the app is open: nothing of it runs with none.
    private var running: CoroutineScope? = null

    // Across runs too: a sign-in that came while no screen was open isn't checked on the last one's verdict.
    private var checkedOn: String? = null

    init {
        // With no screen open: a sign-in other than the one last checked, or none, leaves nothing of it for the next screen.
        scope.launch {
            signIn.token.collect { token ->
                if (running == null && token != checkedOn) {
                    away.value = false
                    _state.value = MiniAppGateState()
                }
            }
        }
    }

    /** A screen opened: the app's sign-in is checked while one is, never before and never after. */
    fun start() {
        signIn.opened()
        if (!using) signIn.used()
        using = true
        if (running != null) return
        val run = scope + SupervisorJob(scope.coroutineContext.job)
        running = run
        // The hook ran on this sign-in already, or is still running from the last screen.
        ready = _state.value.hookRun != null || installing.isLocked
        run.launch {
            try {
                verdicts().collect()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A screen's Try again, or the next one opening, starts it over.
                Logger.e(throwable = e, tag = TAG) { "The gate stopped: ${e.message}" }
                if (running === run) running = null
                _state.update { it.copy(checkFailure = FailureKind.Other) }
                run.cancel()
            }
        }
        run.launch {
            // Without a sign-in a check can only fail.
            combine(checkFailed, hookFailed, signIn.needsSetUp, signIn.token) { check, hook, needs, token ->
                // One that isn't the connection's wins: the banner shows for it.
                listOfNotNull(check, hook).let { failed -> failed.firstOrNull { it != FailureKind.Network } ?: failed.firstOrNull() }
                    .takeIf { !needs && token != null }
            }.collect { failure -> _state.update { it.copy(checkFailure = failure) } }
        }
        run.launch {
            grant.reconnected.collect { if (_state.value.checkFailure == FailureKind.Network) retry() }
        }
        run.launch {
            signIn.failed.collect { failed -> _state.update { it.copy(signInFailed = failed) } }
        }
        run.launch { grant.cancelled.collect { decline() } }
        run.launch { grant.returned.collect { back() } }
        // Every drive of a revoked grant 403s in the same round: one check answers them all.
        run.launch { merge(grant.authorizationFailures, grant.refusals).conflate().collect { refreshNow() } }
        for (drive in mounts) {
            // Once per verdict: a mount the server 403s again waits for the next check.
            run.launch { drive.denied.distinctUntilChanged().filter { it }.collect { if (remounted.add(drive.drive)) reinstall() } }
        }
    }

    // The verdicts on the app's sign-in, applied as they come.
    private fun verdicts() = combine(signIn.needsSetUp, signIn.token, ::Pair).flatMapLatest { (needs, token) ->
        if (token != checkedOn) {
            hookFailed.value = null
            away.value = false
        }
        // Another sign-in, or none: its own check answers, not the last one's.
        if (token == null || checkedOn != null && checkedOn != token) {
            checking?.cancel()
            _verdict.value = PermissionCheckResult.Unknown
        }
        checkedOn = token
        // A sign-in again keeps the content up while its check runs.
        var stays = token != null && _state.value.installed == true
        when {
            // A sign-in wins: needsSetUp follows the token a moment later.
            token != null -> {
                // Unreadable is not on this device: the check decides.
                val here = try {
                    onDevice()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(throwable = e, tag = TAG) { "Couldn't read whether the app is on this device: ${e.message}" }
                    false
                }
                // An app on this device opens on what it has while its check runs, and under its banner if the check fails.
                stays = stays || here
                refresh()
                combine(verdict, away, declinedOn) { verdict, away, declinedOn ->
                    val checked = verdict != PermissionCheckResult.Unknown
                    val unreadable = verdict.details?.unreadableDrives.orEmpty()
                    stays = stays || checked
                    Verdict(
                        token,
                        installed = true.takeIf { stays },
                        granted = verdict == PermissionCheckResult.AllGranted,
                        missing = verdict is PermissionCheckResult.Missing,
                        ready = checked && (ownDrive == null || unreadable.reads(ownDrive)),
                        unmounted = checked && mounts.any { unreadable.reads(it.drive) && !it.mounted() },
                        away = away,
                        declined = declinedOn == token,
                    )
                }
            }
            needs -> {
                try {
                    onNotInstalled()
                } catch (e: Exception) {
                    Logger.e(throwable = e, tag = TAG) { "Clearing up after the app failed: ${e.message}" }
                }
                flowOf(Verdict(token, installed = false))
            }
            else -> flowOf(Verdict(token, installed = null))
        }
    }.onEach { verdict ->
        val was = _state.value
        _state.update { now ->
            val run = now.hookRun?.takeIf { verdict.installed == true && it.token == verdict.token }
            now.copy(
                installed = verdict.installed,
                granted = verdict.granted,
                missing = verdict.missing,
                away = verdict.away,
                declined = verdict.declined,
                hookRun = run,
            )
        }
        // A grant answers the no.
        if (verdict.granted) declinedOn.value = null
        remounted.clear()
        val lost = verdict.unmounted && !installing.isLocked
        if (verdict.installed == true && verdict.ready && (!ready || verdict.granted && !was.granted || lost)) {
            signIn.withdraw()
            install(verdict.token!!)
        }
        ready = verdict.ready
    }

    private var using = false
    private val remounted = mutableSetOf<TargetDrive>()

    // What a run found stays for the next screen on the same sign-in; another sign-in starts over (see init).
    private fun stop() {
        running?.cancel()
        running = null
        if (using) signIn.closed()
        using = false
    }

    /** "Set it up": the app's Set up first when it has no sign-in, whose sign-in checks again. */
    fun setUp() {
        declinedOn.value = null
        away.value = false
        signIn.press { refreshNow() }
    }

    /** Try again after a failed check or hook: a no, and the owner console still open, stand. */
    fun retry() {
        if (running == null && hosts.value.isNotEmpty()) return start()
        if (hookFailed.value != null) reinstall()
        refresh()
    }

    fun syncAgain() {
        scope.launch { syncDrives() }
        retry()
    }

    /** The hook again on this sign-in, failed or not, while the app is installed and its grant reads its drive. */
    fun reinstall() {
        val token = signIn.token.value
        if (ready && _state.value.installed == true && token != null) install(token)
    }

    /** The "needs more access" banner: a no is taken back, and the dialog asks again. */
    fun askAgain() {
        declinedOn.value = null
        away.value = false
        refresh()
    }

    /** No, in the dialog or in the owner console: the dialog doesn't ask on this sign-in until asked to. */
    fun decline() {
        declinedOn.value = signIn.token.value
        away.value = false
        signIn.withdraw()
    }

    /** The owner console didn't open (a blocked window): the dialog asks again. */
    fun ownerConsoleDidNotOpen() {
        away.value = false
        _state.update { it.copy(away = false) }
    }

    /** The dialog opened the owner console: it doesn't ask while the user is there. */
    fun openedOwnerConsole() {
        opens++
        away.value = true
        // At once, for a screen marking itself away on the same click.
        _state.update { it.copy(away = true) }
    }

    // Back from the owner console: the dialog waits for a verdict fetched now, or a grant just given would ask.
    private fun back() {
        val open = opens
        scope.launch {
            refreshNow()
            // Gone to the console again meanwhile: still away.
            if (opens == open) away.value = false
        }
    }

    // One run at a time; a failure is the check's failure, with its Try again, on the sign-in it ran for only.
    // Once queued a hook runs and finishes, even if its screen leaves: a mount or a grant's run cut short stays undone.
    private fun install(token: String) = scope.launch {
        withContext(NonCancellable) { installing.withLock { runHook(token) } }
    }

    private suspend fun runHook(token: String) {
        try {
            // A hook waiting on something that won't come for this sign-in gives the lock up when the sign-in changes.
            val ran = merge(flow { emit(mount()) }, signIn.token.filter { it != token }.map { false }).first()
            if (!ran || signIn.token.value != token) return
            hookFailed.value = null
            _state.update { now ->
                if (now.installed != true) return@update now
                now.copy(hookRun = MiniAppHookRun(token, (now.hookRun?.count ?: 0) + 1))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = FailureKind.of(e)
            if (failure != FailureKind.Network) Logger.e(throwable = e, tag = TAG) { "Setting up the installed app failed: ${e.message}" }
            if (signIn.token.value == token) hookFailed.value = failure
        }
    }

    // False when the grant no longer reads the app's own drive: a run queued before that installs nothing.
    private suspend fun mount(): Boolean {
        val unreadable = verdict.value.details?.unreadableDrives.orEmpty()
        if (ownDrive != null && !unreadable.reads(ownDrive)) return false
        for (drive in mounts) if (unreadable.reads(drive.drive)) drive.mount()
        return true
    }

    // The newest ask wins: a check started before it may answer for a grant that has changed since.
    private fun refresh() {
        checking?.cancel()
        checking = scope.launch { check() }
    }

    // Until the verdict lands, or the check fails; a check cancelled by a newer one waits for that one.
    private suspend fun refreshNow() {
        refresh()
        while (checking?.isActive == true) checking?.join()
    }

    private suspend fun check() {
        checkFailed.value = null
        try {
            val verdict = grant.check() ?: return
            // A Missing verdict's URL builder never compares equal: one asking the same leaves the last in place.
            _verdict.update { last -> if (last.details?.asksTheSame(verdict.details) == true) last else verdict }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = FailureKind.of(e)
            if (failure != FailureKind.Network) Logger.e(throwable = e, tag = TAG) { "Checking the app's grant failed: ${e.message}" }
            checkFailed.value = failure
        }
    }

    /** Until the whole grant is there. */
    suspend fun granted() {
        state.first { it.granted }
    }

    /** Until the grant has all the app asks on its own drive: writing into it, as a share into the app does, needs no more. */
    suspend fun ownDriveGranted() {
        val drive = checkNotNull(ownDrive) { "The app has no drive of its own" }
        combine(state, verdict) { now, verdict ->
            now.granted || verdict.details?.missingDrives?.none { it.alias.sameDrive(drive.alias) } == true
        }.first { it }
    }

    /** Back on the screen: back from the owner console, or a permission still missing is checked again. */
    fun resumed() {
        val now = _state.value
        when {
            now.away -> back()
            now.installed == true && !now.granted -> refresh()
        }
    }

    fun signInAgain() = signIn.signInAgain()

    private val hosts = MutableStateFlow<List<Any>>(emptyList())

    /** The screen of the app that shows its dialog and prompts: the last of them opened. */
    val dialogHost: StateFlow<Any?> = hosts.map { it.lastOrNull() }.stateIn(scope, SharingStarted.Eagerly, null)

    fun hosted(host: Any) = hosts.update { it + host }

    fun left(host: Any) {
        if (hosts.updateAndGet { it - host }.isEmpty()) stop()
    }

    /** The set-up screen was dismissed. */
    fun dismissed() = signIn.withdraw()
}

private fun String.sameDrive(id: Uuid) = compareStringUuId(this, id.toString())

private fun List<TargetDriveAccessRequest>.reads(drive: TargetDrive) = none { it.alias.sameDrive(drive.alias) && it.type.sameDrive(drive.type) }

private const val TAG = "MiniAppGate"

internal val PermissionCheckResult.details get() = (this as? PermissionCheckResult.Missing)?.details

private fun MissingPermissionsResult.asksTheSame(other: MissingPermissionsResult?) =
    other != null && missingDrives == other.missingDrives && unreadableDrives == other.unreadableDrives && missingPermissions == other.missingPermissions

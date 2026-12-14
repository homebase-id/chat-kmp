package id.homebase.core.ui.screens.syncprompt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.sync.DriveState
import id.homebase.api.sync.DriveStatus
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.SyncPrompt
import id.homebase.api.sync.syncPrompt
import id.homebase.api.youauth.AppDrives
import id.homebase.core.config.MiniApp
import id.homebase.core.config.miniAppOf
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.session.IdentityScoped
import id.homebase.core.ui.screens.privatedrive.SignInAgainAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

data class DriveSyncPromptUiState(
    val prompt: SyncPrompt? = null,
    val signInFailed: Boolean = false,
    /** The apps [SyncPrompt.SetUp] is for: a drive of theirs turned on here, and no sign-in. */
    val appsToSetUp: List<MiniApp> = emptyList(),
    /** The apps a [SyncPrompt.SignInAgain] is for, when only their missing drive keys ask; empty for the own drives'. */
    val appsMissingKey: List<MiniApp> = emptyList(),
)

/** One prompt, whichever of the own drives failed, or whichever app with a drive turned on has no sign-in. */
@OptIn(ExperimentalCoroutinesApi::class)
class DriveSyncPromptViewModel(
    private val driveSyncManager: DriveSyncManager,
    private val optIn: PrivateDriveOptIn,
    private val appDrives: AppDrives,
    private val chatQuery: DriveQueryProvider,
) : ViewModel(), IdentityScoped {
    private val _uiState = MutableStateFlow(DriveSyncPromptUiState(prompt = syncPrompt(driveSyncManager.driveStatuses.value)))
    val uiState: StateFlow<DriveSyncPromptUiState> = _uiState.asStateFlow()

    private val signIn = SignInAgainAction(optIn, viewModelScope) { failed -> _uiState.update { it.copy(signInFailed = failed) } }
    val openSignIn: Flow<String> = signIn.open

    // Per signed-out app; asked again after a sign-in again, which may follow its install elsewhere.
    private val installed = MutableStateFlow<Map<MiniApp, Boolean>>(emptyMap())
    private val checking = mutableSetOf<MiniApp>()
    private var generation = 0
    // Asks the turned-on apps again after a sign-in again, also when no answer changed.
    private val rechecks = MutableStateFlow(0)
    // Each app with a turned-on drive its sign-in has no key for, with that sign-in.
    private var lacking: List<Pair<MiniApp, String>> = emptyList()
    // Each app's sign-in when a Sign in again was pressed here; a later one still lacking the key is the app's screen's.
    private val askedAgain = mutableMapOf<MiniApp, String>()

    init {
        // "Not installed" may be stale after it (installed elsewhere); "installed" stays, so its banner doesn't blink.
        viewModelScope.launch {
            optIn.signedInAgain.collect {
                generation++
                checking.clear()
                installed.update { known -> known.filterValues { it } }
                rechecks.update { it + 1 }
            }
        }
        viewModelScope.launch {
            val perApp = appDrives.apps.mapNotNull { (app, drives) ->
                val miniApp = miniAppOf(app.session.app) ?: return@mapNotNull null
                val aliases = drives.map { it.alias }
                app.session.needsSetUp.map { needs -> (miniApp to aliases).takeIf { needs } }
            }
            val signedOut = if (perApp.isEmpty()) flowOf(emptyList()) else combine(perApp) { apps -> apps.filterNotNull() }
            // Chat's sign-in again brings every app's sign-in with it, and so the key such an app lacks.
            val locked = appDrives.apps.mapNotNull { (app, drives) ->
                val miniApp = miniAppOf(app.session.app) ?: return@mapNotNull null
                val aliases = drives.map { it.alias }
                // A drive off here asks nothing, and an app with none on reads no grant.
                val on = driveSyncManager.driveStatuses.mapNotNull { settledOnHere(it, aliases) }.distinctUntilChanged()
                val lockedHere = on.map { it.isNotEmpty() }.distinctUntilChanged()
                    .flatMapLatest { any ->
                        if (!any) flowOf(false) else combine(on, app.driveKeys.lockedDrives) { onHere, locked -> locked.any { it in onHere } }
                    }
                    .onStart { emit(false) }
                combine(lockedHere, app.session.signIn) { locked, token -> token?.takeIf { locked }?.let { miniApp to it } }
                    .distinctUntilChanged()
                    .flowOn(Dispatchers.Default)
            }
            val lackingKeys = if (locked.isEmpty()) flowOf(emptyList()) else combine(locked) { apps -> apps.filterNotNull() }
            combine(driveSyncManager.driveStatuses, signedOut, installed, rechecks, lackingKeys) { statuses, signedOutApps, known, _, lackingNow ->
                val turnedOn = signedOutApps.filter { (_, aliases) -> aliases.any { it in statuses } }.map { (miniApp, _) -> miniApp }
                // Kept across a reconnect that empties the statuses for a moment; dropped once the app signs in.
                val signedOutNow = signedOutApps.mapTo(HashSet()) { (miniApp, _) -> miniApp }
                installed.update { it.filterKeys { app -> app in signedOutNow } }
                // Beside the prompt, not in front of it: the own drives' prompt never waits on this request.
                turnedOn.filter { it !in known && checking.add(it) }.forEach { app ->
                    val asked = generation
                    launch {
                        val answer = isInstalled(app)
                        if (asked != generation) return@launch
                        checking.remove(app)
                        installed.update { it + (app to answer) }
                    }
                }
                // A reconnect empties the statuses for a moment: the apps to set up stay as they were.
                val toSetUp = if (statuses.isEmpty()) _uiState.value.appsToSetUp.filter { it in signedOutNow } else turnedOn.filter { known[it] == true }
                lacking = lackingNow
                val keyApps = stillToAsk(lackingNow, askedAgain)
                _uiState.update {
                    val (prompt, onlyKey) = promptWithKey(statuses, it.prompt, it.appsMissingKey.isNotEmpty(), setUp = toSetUp.isNotEmpty(), keyApps.isNotEmpty())
                    // An earlier sign-in that couldn't start says nothing about a later prompt.
                    it.copy(
                        prompt = prompt,
                        signInFailed = it.signInFailed && prompt == it.prompt,
                        appsToSetUp = toSetUp,
                        appsMissingKey = if (onlyKey) keyApps else emptyList(),
                    )
                }
            }.collect()
        }
    }

    // An uninstalled app's Set up is on its own screen only; a failed check counts as installed, so an app off isn't missed.
    private suspend fun isInstalled(app: MiniApp): Boolean = try {
        chatQuery.isAppRegistered(app.app.slug)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        true
    }

    /** The new token, or the drive key it brings, reconnects and syncs every drive again; on Set up its apps install first. */
    fun signInAgain() = _uiState.value.let { state ->
        // Chat's sign-in again brings every app's, whichever banner asked.
        lacking.forEach { (app, token) -> askedAgain[app] = token }
        signIn.start(setUp = if (state.prompt == SyncPrompt.SetUp) state.appsToSetUp else emptyList())
    }

    /** A failed local write doesn't clear up by itself: only this or the next reconnect tries it again. */
    fun tryAgain() {
        viewModelScope.launch { driveSyncManager.syncAll() }
    }
}

/**
 * [syncPrompt], then an app whose sign-in lacks a key; second, whether only the key asked. Such a prompt isn't held
 * through a resync as [previous]: the key's arrival already ends it.
 */
internal fun promptWithKey(
    statuses: Map<Uuid, DriveStatus>,
    previous: SyncPrompt?,
    previousOnlyKey: Boolean,
    setUp: Boolean,
    keyMissing: Boolean,
): Pair<SyncPrompt?, Boolean> {
    val own = syncPrompt(statuses, previous.takeUnless { previousOnlyKey }, setUp)
    val prompt = own ?: SyncPrompt.SignInAgain.takeIf { keyMissing }
    return prompt to (own == null && prompt != null)
}

/** The apps of [lacking] still to ask: not one whose sign-in again from this list (its sign-in in [askedAgain]) still lacks the key. */
internal fun stillToAsk(lacking: List<Pair<MiniApp, String>>, askedAgain: Map<MiniApp, String>): List<MiniApp> =
    lacking.filter { (app, token) -> askedAgain[app]?.let { it == token } ?: true }.map { (app, _) -> app }

/**
 * Which of [aliases] are turned on here, or null while the statuses are still settling: a reconnect empties them and
 * mounts Chat's drives before the apps', each starting unsynced.
 */
internal fun settledOnHere(statuses: Map<Uuid, DriveStatus>, aliases: List<Uuid>): Set<Uuid>? =
    if (statuses.isEmpty() || statuses.values.any { it.state is DriveState.Initialized || it.state is DriveState.Synchronizing }) null
    else aliases.filterTo(HashSet()) { it in statuses }

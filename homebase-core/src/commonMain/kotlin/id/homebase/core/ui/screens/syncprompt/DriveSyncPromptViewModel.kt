package id.homebase.core.ui.screens.syncprompt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.FailureKind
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
    // "Installed" answers asked again after a sign-in again: a failed check counted as one, or the app since uninstalled.
    private val stale = mutableSetOf<MiniApp>()
    private var generation = 0
    // Asks the turned-on apps again after a sign-in again, also when no answer changed.
    private val rechecks = MutableStateFlow(0)
    // Apps that lacked their key when a sign-in again came: one still lacking it is its own screen's, until its drive
    // settles without that failure (synced, another failure, or turned off here).
    private val askedAgain = mutableSetOf<MiniApp>()
    // Every app lacking its key, asked or not: held while its drive syncs again.
    private var lacking: List<MiniApp> = emptyList()

    init {
        // "Not installed" may be stale after it (installed elsewhere); "installed" stays until asked again, so its banner doesn't blink.
        viewModelScope.launch {
            optIn.signedInAgain.collect {
                generation++
                askedAgain += lacking
                checking.clear()
                installed.update { known -> known.filterValues { it } }
                stale += installed.value.keys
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
            val appAliases = appDrives.apps.mapNotNull { (app, drives) -> miniAppOf(app.session.app)?.let { it to drives.map { d -> d.alias } } }
            combine(driveSyncManager.driveStatuses, signedOut, installed, rechecks) { statuses, signedOutApps, known, _ ->
                val turnedOn = signedOutApps.filter { (_, aliases) -> aliases.any { it in statuses } }.map { (miniApp, _) -> miniApp }
                // Kept across a reconnect that empties the statuses for a moment; dropped once the app signs in.
                val signedOutNow = signedOutApps.mapTo(HashSet()) { (miniApp, _) -> miniApp }
                installed.update { it.filterKeys { app -> app in signedOutNow } }
                stale.retainAll(signedOutNow)
                // Beside the prompt, not in front of it: the own drives' prompt never waits on this request.
                turnedOn.filter { (it !in known || stale.remove(it)) && checking.add(it) }.forEach { app ->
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
                // An app without its own sign-in needs its Set up, which Chat's sign-in again doesn't do.
                lacking = appsLackingKey(statuses, appAliases, lacking).filter { it !in signedOutNow }
                askedAgain -= appsNoLongerLocked(statuses, appAliases)
                // Chat's sign-in again brings every app's sign-in with it, and so the key such an app lacks.
                val keyApps = lacking.filter { it !in askedAgain }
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

    // Set up's apps are installed, so the sign-in alone brings their tokens; nesting their owner pages overflows 8 KB.
    fun signInAgain() = signIn.start()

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

/** A reconnect is still mounting the drives: emptied, then Chat's own first, each starting Initialized. */
private fun mounting(statuses: Map<Uuid, DriveStatus>): Boolean =
    statuses.isEmpty() || statuses.values.any { !it.isRemote && !it.ownedByApp && !it.waiting && it.state is DriveState.Initialized }

/**
 * The apps with a drive on here that failed for want of its key. While one of an app's drives syncs again, or a
 * reconnect is still mounting, it stays as in [previous].
 */
internal fun appsLackingKey(statuses: Map<Uuid, DriveStatus>, apps: List<Pair<MiniApp, List<Uuid>>>, previous: List<MiniApp>): List<MiniApp> =
    apps.filter { (app, aliases) ->
        val mine = aliases.mapNotNull { statuses[it]?.state }
        when {
            mine.any { (it as? DriveState.Failed)?.reason == FailureKind.NoDriveKey } -> true
            mine.isEmpty() && mounting(statuses) -> app in previous
            mine.any { it is DriveState.Initialized || it is DriveState.Synchronizing } -> app in previous
            else -> false
        }
    }.map { (app, _) -> app }

/** The apps whose drives here all settled without the missing key: synced, failed otherwise, or none on here once mounted. */
internal fun appsNoLongerLocked(statuses: Map<Uuid, DriveStatus>, apps: List<Pair<MiniApp, List<Uuid>>>): Set<MiniApp> =
    if (mounting(statuses)) emptySet()
    else apps.filter { (_, aliases) ->
        aliases.mapNotNull { statuses[it]?.state }.all { it is DriveState.Completed || (it is DriveState.Failed && it.reason != FailureKind.NoDriveKey) }
    }.mapTo(HashSet()) { (app, _) -> app }

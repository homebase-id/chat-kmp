@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.privatedrive

import kotlinx.coroutines.flow.SharedFlow
import id.homebase.api.youauth.SignInAgainResult
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import id.homebase.api.youauth.AppSession
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.isTransientNetworkFailure
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.MutableSharedFlow
import id.homebase.api.youauth.AppDrives
import id.homebase.api.youauth.AppDriveKeys
import id.homebase.api.youauth.PermissionCallback
import id.homebase.api.common.OdinId
import co.touchlab.kermit.Logger
import id.homebase.api.generateUuidString
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.api.youauth.YouAuthState
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.storage.SharedPreferences
import id.homebase.api.crypto.HashUtil
import id.homebase.core.config.AppConfig
import id.homebase.core.config.MiniApp
import id.homebase.core.config.returnUrl
import id.homebase.core.config.appPermissions
import id.homebase.core.config.circleDriveTargetRequest
import id.homebase.core.config.emailLabeledDrive
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.config.targetDriveAccessRequest
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.core.settings.UserPreferences
import io.ktor.http.formUrlEncode
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "PrivateDriveOptIn"

/** A drive a mini-app can make zero knowledge, and the owner console's reason for converting it; offered to everyone, or in the developer menu only. */
data class PrivateDrive(val alias: Uuid, val redeal: List<Pair<String, String>>, val offeredToEveryone: Boolean = false)

val VaultPrivateDrive = PrivateDrive(vaultLabeledDrive.drive.alias, listOf("redeal" to "vault-private"))

val FilesyncPrivateDrive = PrivateDrive(
    FilesyncProtocol.DriveAlias,
    listOf("redeal" to "drive-private", "drive" to FilesyncProtocol.DriveAlias.toString(), "model" to "selectiveShare"),
)

val EmailPrivateDrive = PrivateDrive(
    emailLabeledDrive.drive.alias,
    listOf("redeal" to "drive-private", "drive" to emailLabeledDrive.drive.alias.toString(), "model" to "private"),
)

val LocationPrivateDrive = PrivateDrive(
    locationLabeledDrive.drive.alias,
    listOf("redeal" to "drive-private", "drive" to locationLabeledDrive.drive.alias.toString(), "model" to "selectiveShare"),
    offeredToEveryone = true,
)

/** [needsSignIn]: the drive is private and this device signed in before it could get the key. [offerMakePrivate]: while it isn't private. */
data class PrivateDriveState(val needsSignIn: Boolean = false, val offerMakePrivate: Boolean = false)

/** A mini-app's way to make its drive zero knowledge in the owner console, and to sign in again for the key. */
class PrivateDriveOptIn(
    private val youAuthFlowManager: YouAuthFlowManager,
    private val userPreferences: UserPreferences,
    private val appScope: CoroutineScope,
    private val appDrives: AppDrives,
    private val eventBus: EventBus,
) : SignInPages {
    // An app's drive is known only once its grant is read from the server.
    private val shownDrives = ShownPrivateDrives()

    // lockedDrives drops a read that locks what an unreachable one did, so a reread tells the banners itself.
    private val reread = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val developer get() = userPreferences.preferenceState.map { it.showDeveloperMenu }.distinctUntilChanged()

    fun state(drive: PrivateDrive): Flow<PrivateDriveState> = appDrives.appOf(drive.alias)?.let { app ->
        val identity = signedInIdentity?.domainName
        val states = appDriveState(drive, app.session, app.driveKeys, merge(signedInAgain, reread)).shownFirst({ identity?.let { shownDrives.of(it, drive.alias, app.session.signIn.value) } }) { signIn, state ->
            identity?.let { shownDrives.remember(it, drive.alias, signIn, state) }
        }
        combine(states, developer) { state, developer -> state.offeredTo(drive, developer) }.distinctUntilChanged()
    } ?: combine(
        ZkKeyStore.lockedDrives,
        ZkKeyStore.zeroKnowledgeDrives,
        developer,
    ) { locked, zeroKnowledge, developer -> privateDriveState(drive, locked, zeroKnowledge, developer) }.distinctUntilChanged()

    /** [state] for a page alone to collect: that asks the server, so what's collected from the start doesn't carry it. */
    fun stateOnPage(drive: PrivateDrive, page: CoroutineScope): StateFlow<PrivateDriveState> =
        state(drive).stateIn(page, SharingStarted.WhileSubscribed(5_000), currentState(drive))

    fun currentState(drive: PrivateDrive): PrivateDriveState = appDrives.appOf(drive.alias)?.let { app ->
        signedInIdentity?.let { shownDrives.of(it.domainName, drive.alias, app.session.signIn.value) }?.offeredTo(drive, userPreferences.preferenceState.value.showDeveloperMenu)
            ?: PrivateDriveState()
    } ?: privateDriveState(
        drive,
        ZkKeyStore.lockedDrives.value,
        ZkKeyStore.zeroKnowledgeDrives.value,
        userPreferences.preferenceState.value.showDeveloperMenu,
    )

    /** Reads the app's grants now; whether this device then opens [drive]. On the app's scope: a screen left meanwhile mustn't cut the key store's write short. */
    fun reread(drive: PrivateDrive): Deferred<Boolean> = appScope.async(Dispatchers.Default) {
        val app = appDrives.appOf(drive.alias) ?: run {
            ZkKeyStore.reread()
            return@async ZkKeyStore.driveKey(drive.alias) != null
        }
        // An app's own drive is in its own grant, which Chat's keys don't hold.
        app.driveKeys.forget()
        try {
            app.driveKeys.openingKey(drive.alias) != null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }.also { reread.tryEmit(Unit) }
    }

    /** [app]'s Set up and the sign-in after it, ended by this sign-in's own result, not another's. */
    override suspend fun setUp(app: MiniApp, session: AppSession, open: suspend (url: String) -> Unit, failed: suspend () -> Unit): SetUpOutcome {
        val signInId = generateUuidString()
        return setUpEnded(signInId, youAuthFlowManager.signInAgainResults, eventBus.events, { session.signedIn }) {
            signInAgain(open, failed, setUp = app, signInId = signInId)
        }
    }

    /** Each sign-in again that finished: what a screen read before may have changed. */
    val signedInAgain: Flow<Unit> = youAuthFlowManager.signInAgainResults.filter { it.signedIn }.map { }

    private val signedInIdentity get() = (youAuthFlowManager.authState.value as? YouAuthState.Authenticated)?.identity

    /** Null when signed out. */
    suspend fun signInAgainUrl(signInId: String = generateUuidString(), identity: OdinId? = signedInIdentity): String? {
        identity ?: return null
        return youAuthFlowManager.authorize(
            identity = identity,
            appId = AppConfig.APP_ID,
            appName = AppConfig.APP_NAME,
            appSlug = AppConfig.APP.slug,
            drives = targetDriveAccessRequest,
            permissions = appPermissions,
            circleDrives = circleDriveTargetRequest,
            again = true,
            signInId = signInId,
        )
    }

    override suspend fun signInAgain(open: suspend (url: String) -> Unit, failed: suspend () -> Unit) = signInAgain(open, failed, setUp = null)

    /** [signInAgainUrl], opened: false when signed out or it failed. [setUp] first installs on its owner page, if missing. */
    suspend fun signInAgain(
        open: suspend (url: String) -> Unit,
        failed: suspend () -> Unit,
        setUp: MiniApp? = null,
        signInId: String = generateUuidString(),
    ): Boolean {
        val url = try {
            val identity = signedInIdentity ?: return false
            // Before the sign-in's URL: on desktop returnUrl() starts the callback server its redirect must name.
            // Short: the sign-in's URL twice, wrapped once more by a login, is over the server's 8 KB request line.
            val canceled = if (setUp == null) "" else PermissionCallback.canceledUrl(returnUrl(), requester = setUpRequester(signInId))
            val signIn = signInAgainUrl(signInId, identity) ?: return false
            // An installed app's owner page only says so and goes on.
            setUp?.registration?.url(identity.domainName, returnUrl = signIn, cancelUrl = canceled) ?: signIn
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e, TAG) { "Couldn't start signing in again" }
            failed()
            return false
        }
        open(url)
        return true
    }

    /** The owner console's password page, which converts [drive] and returns to [returnUrl]. Null when signed out. */
    fun makePrivateUrl(drive: PrivateDrive, returnUrl: String): String? =
        signedInIdentity?.let { makePrivateUrl(it.domainName, drive, returnUrl) }

    fun completeSignIn(url: String) {
        // A cancelled Set up comes back through the sign-in's session on iOS, whose scheme it shares: told as elsewhere.
        PermissionCallback.parse(url).takeIf { it.requester?.startsWith(SET_UP_REQUESTER) == true }?.let { eventBus.tryEmit(it.event); return }
        // Main, as every other caller: the flow's pending sign-ins aren't guarded against two threads.
        appScope.launch(Dispatchers.Main) { youAuthFlowManager.handleCallback(url) }
    }
}

/** [SignedIn]: the app is signed in. [Failed]: it couldn't start, or its sign-in ended without the app. */
enum class SetUpOutcome { SignedIn, Cancelled, Failed }

/** [start]s a Set up's sign-in and waits for it: see [PrivateDriveOptIn.setUp]. [events] may replay one from before. */
internal suspend fun setUpEnded(
    signInId: String,
    results: Flow<SignInAgainResult>,
    events: SharedFlow<BackendEvent>,
    signedIn: () -> Boolean,
    start: suspend () -> Boolean,
): SetUpOutcome = coroutineScope {
    // The bus replays its last event, from before this Set up.
    val cancels = events.drop(events.replayCache.size)
    val ended = async(start = CoroutineStart.UNDISPATCHED) {
        merge(
            // Replaced by a newer sign-in again, or ended by a sign-out: nothing failed here.
            results.filter { it.signInId == signInId }.map {
                when {
                    it.signedIn -> SetUpOutcome.SignedIn
                    it.dropped -> SetUpOutcome.Cancelled
                    else -> SetUpOutcome.Failed
                }
            },
            cancels.filterIsInstance<BackendEvent.PermissionsExtensionCanceled>().filter { it.requester == setUpRequester(signInId) }
                .map { SetUpOutcome.Cancelled },
        ).first()
    }
    if (!start()) {
        ended.cancel()
        return@coroutineScope SetUpOutcome.Failed
    }
    ended.await().let { if (it == SetUpOutcome.SignedIn && !signedIn()) SetUpOutcome.Failed else it }
}

/**
 * What each app drive's banners last showed, per identity and the app's sign-in they were read under, for a screen to open
 * with until the grant is read again. A sign-in not read yet can't be told apart, so it opens with the last one.
 */
internal class ShownPrivateDrives(
    private val get: (String) -> String? = SharedPreferences::getString,
    private val put: (String, String) -> Unit = SharedPreferences::putString,
) {
    fun of(identity: String, alias: Uuid, signIn: String?): PrivateDriveState? {
        val (readUnder, needsSignIn, notPrivate) = get(key(identity, alias))?.split(',')?.takeIf { it.size == 3 } ?: return null
        if (signIn != null && readUnder != fingerprint(signIn)) return null
        return PrivateDriveState(needsSignIn = needsSignIn == "true", offerMakePrivate = notPrivate == "true")
    }

    fun remember(identity: String, alias: Uuid, signIn: String?, state: PrivateDriveState) =
        put(key(identity, alias), "${signIn?.let(::fingerprint).orEmpty()},${state.needsSignIn},${state.offerMakePrivate}")

    private fun key(identity: String, alias: Uuid) = "private_drive_shown_${identity}_$alias"

    // The token itself isn't kept outside the secure store.
    private fun fingerprint(signIn: String) = HashUtil.sha256Sync(signIn.encodeToByteArray()).take(8).toByteArray().toHexString()
}

/**
 * What was last [shown] first, then the live state, remembered as it comes. A live state not known keeps the newest one
 * read under the same sign-in, else shows what is [shown] by then, under the sign-in known by then.
 */
internal fun Flow<ReadDriveState>.shownFirst(shown: () -> PrivateDriveState?, remember: (signIn: String?, PrivateDriveState) -> Unit): Flow<PrivateDriveState> = flow {
    shown()?.let { emit(it) }
    var last: ReadDriveState? = null
    collect { live ->
        live.state?.let { state ->
            if (live.known) remember(live.signIn, state)
            last = live
        }
        emit(live.state ?: last?.takeIf { it.signIn == live.signIn }?.state ?: shown() ?: PrivateDriveState())
    }
}.distinctUntilChanged()

// Chat's keys may not hold an app's own drive; a missing sign-in is the app's Set up, never this drive's.
// Not known until the grant answers, or while it can't be reached, rather than not private. The developer menu is applied by state().
@OptIn(ExperimentalCoroutinesApi::class)
internal fun appDriveState(drive: PrivateDrive, session: AppSession, keys: AppDriveKeys, rereads: Flow<Unit>): Flow<ReadDriveState> = combine(
    session.signIn,
    session.needsSetUp,
    rereads.onStart { emit(Unit) },
    keys.lockedDrives,
) { token, needsSetUp, _, locked -> Triple(token, needsSetUp, locked) }
    .transformLatest { (token, needsSetUp, locked) ->
        // Shows what's remembered under this sign-in until it answers, never an earlier sign-in's.
        emit(ReadDriveState(token, null))
        // A start that hasn't read the app's sign-in yet doesn't know either.
        if (token == null && !needsSetUp) return@transformLatest
        val read = if (token == null) PrivateDriveState() else try {
            // Locked as this read found it: lockedDrives may not have answered for a new sign-in yet.
            val zeroKnowledge = keys.isZeroKnowledgeDrive(drive.alias)
            PrivateDriveState(needsSignIn = zeroKnowledge && keys.openingKey(drive.alias) == null, offerMakePrivate = !zeroKnowledge)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isTransientNetworkFailure()) return@transformLatest
            null
        }
        emit(ReadDriveState(token, read ?: PrivateDriveState(needsSignIn = drive.alias in locked), known = read != null))
    }
    .distinctUntilChanged()

// [state] null: not known yet. A failed read's guess ([known] false) is shown but not opened with next time.
internal data class ReadDriveState(val signIn: String?, val state: PrivateDriveState?, val known: Boolean = true)

internal fun PrivateDriveState.offeredTo(drive: PrivateDrive, developer: Boolean) =
    copy(offerMakePrivate = offerMakePrivate && (developer || drive.offeredToEveryone))

internal fun privateDriveState(drive: PrivateDrive, locked: Set<Uuid>, zeroKnowledge: Set<Uuid>, developer: Boolean) =
    PrivateDriveState(needsSignIn = drive.alias in locked, offerMakePrivate = (developer || drive.offeredToEveryone) && drive.alias !in zeroKnowledge)

internal fun makePrivateUrl(domain: String, drive: PrivateDrive, returnUrl: String): String =
    "https://$domain/owner/login?" + (drive.redeal + ("returnUrl" to returnUrl)).formUrlEncode()

internal const val SET_UP_REQUESTER = "app-setup"

// Each Set up's cancel names its own sign-in, so it ends only that one; short, as it rides in every app's install URL.
internal fun setUpRequester(signInId: String) = "$SET_UP_REQUESTER:${signInId.take(8)}"

/** The owner pages a sign-in again opens. */
interface SignInPages {
    suspend fun signInAgain(open: suspend (url: String) -> Unit, failed: suspend () -> Unit): Boolean

    /** [app]'s Set up and the sign-in after it. */
    suspend fun setUp(app: MiniApp, session: AppSession, open: suspend (url: String) -> Unit, failed: suspend () -> Unit): SetUpOutcome
}

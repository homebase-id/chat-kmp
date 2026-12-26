package id.homebase.core.sync

import id.homebase.api.sync.DriveState
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.FirstSync
import id.homebase.api.youauth.HomebaseApp
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.auth.awaitMounted
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.drivesOpened
import id.homebase.core.config.labeledDrives
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/**
 * The single primitive for an optional add-on drive's activation lifecycle (Vault, Moments,
 * Location, Stickers). Centralizes the two operations every add-on otherwise hand-rolls:
 *
 *  - **read** "is this app activated" = the drive is currently mounted, and
 *  - **write** "activate this app" = register (persist to [DriveRegistry]) + mount.
 *
 * There are two kinds of caller:
 *
 *  - **Pre-mounted drives** — mandatory drives (Chat, Contacts) are always mounted, and an
 *    optional drive activated in a previous session is mounted at login by
 *    [AuthConnectionCoordinator]'s registry pre-mount loop. For these, activation is a pure
 *    read: [isActivated] returns true and nothing needs mounting.
 *  - **Enable-on-demand drives** — an optional app the user has not activated yet calls
 *    [activate] exactly once, when the user enables the feature. From then on it is a
 *    pre-mounted drive on every subsequent start.
 *
 * This helper owns ONLY the drive primitive. It does not decide *when* to activate, nor own
 * onboarding, permissions, content creation, or preferences (icon visibility, view mode,
 * tracking toggles) — those remain per-app.
 */
class OptionalDriveActivation(
    private val driveSyncManager: DriveSyncManager,
    private val authConnectionCoordinator: AuthConnectionCoordinator,
    private val driveRegistry: DriveRegistry,
) {
    /**
     * True when [drive] is mounted right now — the activation signal. Works for any drive:
     * mandatory/pre-mounted and already-activated optional drives read true; a
     * not-yet-activated optional drive reads false. This reflects the cross-device
     * [DriveRegistry] (registered drives are pre-mounted at login), so it does not diverge
     * across a user's devices.
     */
    fun isActivated(drive: LabeledDrive): Boolean =
        driveSyncManager.driveStatuses.value.containsKey(drive.drive.alias)

    fun syncState(drive: LabeledDrive): DriveState? =
        driveSyncManager.driveStatuses.value[drive.drive.alias]?.state

    /** Reactive form of [isActivated] for ViewModels / UI. */
    fun isActivatedFlow(drive: LabeledDrive): Flow<Boolean> =
        driveSyncManager.driveStatuses.map { it.containsKey(drive.drive.alias) }

    /**
     * First-time activation: register [drive] (mountDrive persists to [DriveRegistry] by
     * default) and mount it. Idempotent — a redundant call when the drive is already mounted
     * is a no-op in [AuthConnectionCoordinator] and does not trigger a WebSocket reconnect.
     * Call this only on the user-enable path; pre-mounted / already-registered drives need
     * no call (the login pre-mount loop handles them).
     */
    suspend fun activate(drive: LabeledDrive) = turnOn(
        mounted = isActivated(drive),
        open = { open(drive) },
        mount = { authConnectionCoordinator.mountDrive(drive) },
    )

    /** A screen of [app] opened: its drives that waited for it sync from here on. */
    fun open(app: HomebaseApp) = app.drivesOpened.forEach(::open)

    fun open(drive: LabeledDrive) = driveSyncManager.openDrive(drive.drive.alias)

    fun firstSync(drive: LabeledDrive): StateFlow<FirstSync> = driveSyncManager.firstSync(drive.drive.alias)

    fun firstSync(app: HomebaseApp): StateFlow<FirstSync> = driveSyncManager.firstSyncOf(app.drives.map { it.alias })

    /** Try again after a failed first sync. */
    fun syncAgain(app: HomebaseApp) = app.labeledDrives.forEach(::syncAgain)

    fun syncAgain(drive: LabeledDrive) {
        // syncDrive throws on a drive that isn't mounted, which it may stop being between the check and the call.
        if (isActivated(drive)) runCatching { driveSyncManager.syncDrive(drive.drive.alias) }
    }

    /** A gated app's install hook; [first] runs just before it registers the drive. */
    suspend fun mountOnInstall(drive: LabeledDrive, first: suspend () -> Unit = {}) = mountOnInstall(
        mounted = { isActivated(drive) },
        registered = { driveRegistry.hasDrive(drive.drive.alias) },
        loginMounted = { authConnectionCoordinator.loginMount.awaitMounted() },
        activate = {
            first()
            activate(drive)
        },
        mountAgain = { authConnectionCoordinator.mountDrive(drive, persist = false) },
        mountDenied = { authConnectionCoordinator.mountDenied(drive) },
    )
}

// Turning an app on opens it; one already on, as a sticker's save finds it, stays as it is.
internal suspend fun turnOn(mounted: Boolean, open: () -> Unit, mount: suspend () -> Unit) {
    if (!mounted) open()
    mount()
}

// A registered drive is the login pre-mount's: mounted here first, it would rewrite the registry and refresh the socket.
// One the pre-mount left unmounted (taken down since) mounts once it has run, the registry left as it is.
internal suspend fun mountOnInstall(
    mounted: () -> Boolean,
    registered: suspend () -> Boolean,
    loginMounted: suspend () -> Unit,
    activate: suspend () -> Unit,
    mountAgain: suspend () -> Unit,
    mountDenied: suspend () -> Unit,
) {
    if (mounted()) return
    if (registered()) {
        loginMounted()
        // Its gate stops the wait on another sign-in; a drive taken out of the registry meanwhile is turned off, not installed.
        if (mounted()) return
        check(registered()) { "The drive was taken out of the registry" }
        mountAgain()
    } else {
        activate()
    }
    // Refused on an older grant: the gate runs the hook only once the grant reads it, so it's mounted again.
    if (!mounted()) mountDenied()
    check(mounted()) { "The drive wasn't mounted" }
}

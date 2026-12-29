package id.homebase.api.sync

import id.homebase.api.client.FailureKind
import id.homebase.api.common.OdinId
import kotlin.uuid.Uuid

data class DriveStatus(
    val driveId: Uuid,
    val label: String,
    val state: DriveState,
    /**
     * Owning identity of this drive when it is hosted on a **peer** (a community owner), or null
     * for the logged-in user's own drives. Lets the fail-soft logic treat remote drives differently:
     * they are excluded from the global [SyncState] aggregate, and sync again when a peer comes online, so a
     * single offline owner can never make the whole app read "sync failed" (see DriveSyncManager).
     */
    val ownerOdinId: OdinId? = null,
    // Shown on its app's screen, not app-wide.
    val ownedByApp: Boolean = false,
    /** Syncs only once its app is opened, and no round of it has started. */
    val waiting: Boolean = false,
    // False only for a drive that waited, until a round completes.
    val firstSyncEnded: Boolean = true,
    /** One of the drives a [FirstLoad] waits for, whether or not this session is one: the login screen lists them. */
    val inFirstLoad: Boolean = false,
    /** Null for a drive the session's [FirstLoad] doesn't wait for. */
    val firstLoadPart: FirstLoadPart? = null,
) {
    /** True when this drive is hosted on a peer (owner-hosted), false for own drives. */
    val isRemote: Boolean get() = ownerOdinId != null

    val countsAppWide: Boolean get() = !isRemote && !ownedByApp && !waiting

    val firstSync: FirstSync
        get() = when {
            firstSyncEnded -> FirstSync.Ended
            state is DriveState.Failed -> FirstSync.Failed(state.reason)
            else -> FirstSync.Running
        }
}

sealed interface DriveState {
    data object Initialized                          : DriveState
    data class  Synchronizing(val count: Int = 0)   : DriveState
    data class  Completed(val totalCount: Int = 0)  : DriveState
    data class  Failed(val message: String, val reason: FailureKind = FailureKind.Other) : DriveState
}

sealed interface SyncState {
    data object Idle      : SyncState  // No drives registered
    data object Syncing   : SyncState  // One or more drives are Synchronizing
    data object Completed : SyncState  // All drives Completed, none Failed/Syncing
    data object Failed    : SyncState  // One or more Failed; rest Completed/Initialized
}

/**
 * Aggregate sync state for the global sync indicator. **Remote (owner-hosted) drives are excluded**
 * — a community whose owner is offline/slow must never flip the whole app to [SyncState.Failed] or
 * stall it on [SyncState.Syncing]. Per-community health is surfaced separately by reading that
 * drive's own [DriveStatus]. The aggregate therefore reflects only the user's own drives.
 */
fun computeSyncState(statuses: Map<Uuid, DriveStatus>): SyncState {
    val own = statuses.values.filter { it.countsAppWide }
    return when {
        own.isEmpty()                                       -> SyncState.Idle
        own.any { it.state is DriveState.Synchronizing }    -> SyncState.Syncing
        own.any { it.state is DriveState.Failed }           -> SyncState.Failed
        own.all { it.state is DriveState.Completed }        -> SyncState.Completed
        else                                                -> SyncState.Idle
    }
}

/** [SetUp]: an app with a drive turned on has no sign-in; its setup installs it if it's missing, then signs in. */
enum class SyncPrompt { SignInAgain, SetUp, FreeUpSpace }

/**
 * Null when no failure needs the user. While an own drive syncs again, [previous] stays: a retry or a sign-in
 * mustn't hide the prompt before it has worked. Remote drives are left out, as in [computeSyncState].
 */
fun syncPrompt(statuses: Map<Uuid, DriveStatus>, previous: SyncPrompt? = null, setUp: Boolean = false): SyncPrompt? {
    // The own drives' prompt first: an app still off after its sign-in again asks next.
    val own = ownDrivesPrompt(statuses, previous.takeUnless { it == SyncPrompt.SetUp })
    return if (setUp && own == null) SyncPrompt.SetUp else own
}

private fun ownDrivesPrompt(statuses: Map<Uuid, DriveStatus>, previous: SyncPrompt?): SyncPrompt? {
    val own = statuses.values.filterNot { it.isRemote }
    // An app's own drive failing is its screen's to show, but for a full disk, which is everyone's.
    val reasons = own.mapNotNullTo(HashSet()) { status ->
        (status.state as? DriveState.Failed)?.reason?.takeUnless { status.ownedByApp && it != FailureKind.LocalDatabase }
    }
    return when {
        FailureKind.SessionExpired in reasons || FailureKind.NoDriveKey in reasons -> SyncPrompt.SignInAgain
        FailureKind.LocalDatabase in reasons -> SyncPrompt.FreeUpSpace
        own.any { !it.ownedByApp && it.state is DriveState.Synchronizing } -> previous
        else -> null
    }
}

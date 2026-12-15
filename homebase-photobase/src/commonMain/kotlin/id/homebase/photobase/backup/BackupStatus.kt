package id.homebase.photobase.backup

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

enum class BackupPauseReason {
    BackupOff,
    NoLibraryAccess,
    SignedOut,
    /** The Photos drive is private and this device has no key for it: only a sign-in again brings one. */
    NeedsSignIn,
    /** Locations are to be backed up ([BackupSettings.includeLocations]) and the OS withholds them. */
    LocationsWithheld,
    NoNetwork,
    WaitingForWifi,
    WaitingForCharging,
    LowBattery,
    LowPowerMode,
    StorageFull,
    PhoneStorageLow,
    TooHot,
}

enum class LibraryAccess { None, Limited, Full }

data class BackupFailure(val deviceAssetId: String, val reason: String)

enum class BackupWorkStage { Preparing, Uploading }

/** What the videos left need, when they are all that is left and no background run takes them. */
enum class HeldVideos { Wifi, AppOpen }

/** A photo or video this process is preparing or has handed to the Outbox; [percent] is null until it reports progress. */
data class BackupWork(val isVideo: Boolean, val stage: BackupWorkStage, val percent: Int? = null)

data class BackupStatus(
    val isRunning: Boolean = false,
    /** The run going was started by the user, so asking again would only restart it. */
    val userRunGoing: Boolean = false,
    val pauseReason: BackupPauseReason? = null,
    /** False until the counts are first read from the ledger: until then they are no counts at all. */
    val countsRead: Boolean = false,
    val lastSuccessMs: Long? = null,
    /** Not yet backed up, including [queuedCount]. */
    val pendingCount: Long = 0,
    /** Handed to the Outbox and not yet confirmed, leaving out what the Outbox waits to retry. */
    val queuedCount: Long = 0,
    val uploadingCount: Long = 0,
    val backedUpCount: Long = 0,
    /** Null when some photos' sizes aren't known yet: iOS learns a size only by reading the photo. */
    val backedUpBytes: Long? = 0,
    val remainingBytes: Long? = 0,
    val failures: List<BackupFailure> = emptyList(),
    val failedCount: Long = 0,
    val libraryAccess: LibraryAccess = LibraryAccess.None,
    val canAskForLibrary: Boolean = true,
    val photoLocationsWithheld: Boolean = false,
    val backgroundRefreshOff: Boolean = false,
    val working: List<BackupWork> = emptyList(),
    val heldVideos: HeldVideos? = null,
    /** When the first pending photo is tried again, while all a background run would take wait for that. */
    val retryAtMs: Long? = null,
) {
    private val preparingCount: Long
        get() = working.count { it.stage == BackupWorkStage.Preparing }.toLong()

    /** Nothing has started on these yet. */
    val waitingCount: Long
        get() = (pendingCount - queuedCount - preparingCount).coerceAtLeast(0)

    /** Started: preparing counts too, so a transcode doesn't look like nothing is happening. */
    val inProgressCount: Long
        get() = uploadingCount + queuedCount + preparingCount

    val totalCount: Long
        get() = backedUpCount + pendingCount + uploadingCount

    val progress: Float
        get() = if (totalCount == 0L) 1f else backedUpCount.toFloat() / totalCount

    /** As of the last library check, which is as much as this device can know. */
    val isAllBackedUp: Boolean
        get() = pendingCount == 0L && uploadingCount == 0L && failedCount == 0L &&
            (backedUpCount > 0 || lastSuccessMs != null)

    /** No library check has found anything yet, so zeros here would be no count at all. */
    val nothingCountedYet: Boolean
        get() = countsRead && totalCount == 0L && failedCount == 0L && lastSuccessMs == null
}

enum class BackupIndicator { Working, UpToDate, Waiting, Paused, NeedsAttention }

/** The one reading of a [BackupStatus]: the headline, the status icon and the gallery indicator all come from it. */
sealed class BackupPhase(val indicator: BackupIndicator) {
    data object Off : BackupPhase(BackupIndicator.Paused)

    data object Working : BackupPhase(BackupIndicator.Working)

    data class Paused(val reason: BackupPauseReason) :
        BackupPhase(if (reason in NEEDS_THE_USER) BackupIndicator.NeedsAttention else BackupIndicator.Paused)

    data class Failing(val count: Long) : BackupPhase(BackupIndicator.NeedsAttention)

    data object UpToDate : BackupPhase(BackupIndicator.UpToDate)

    data class Retrying(val atMs: Long) : BackupPhase(BackupIndicator.Waiting)

    data class VideosHeld(val need: HeldVideos) : BackupPhase(BackupIndicator.Paused)

    data object BackgroundRefreshOff : BackupPhase(BackupIndicator.Paused)

    data object Waiting : BackupPhase(BackupIndicator.Waiting)
}

private val NEEDS_THE_USER = setOf(
    BackupPauseReason.StorageFull,
    BackupPauseReason.NoLibraryAccess,
    BackupPauseReason.PhoneStorageLow,
    BackupPauseReason.NeedsSignIn,
    BackupPauseReason.LocationsWithheld,
)

/** The Outbox carries on with what it was handed after the run ends. */
private val BackupStatus.isSending: Boolean get() = uploadingCount > 0 || working.isNotEmpty()

private val RUN_ONLY_PAUSES = setOf(
    BackupPauseReason.WaitingForCharging,
    BackupPauseReason.LowBattery,
    BackupPauseReason.LowPowerMode,
    BackupPauseReason.TooHot,
)

fun backupPhaseOf(status: BackupStatus, backupEnabled: Boolean): BackupPhase {
    if (!backupEnabled) return BackupPhase.Off
    // With the setting on, a BackupOff reason is left over from before it was turned back on.
    val pause = status.pauseReason.takeUnless { it == BackupPauseReason.BackupOff }
    return when {
        // A run checks every pause before it starts work, so a reason still set is the last run's.
        status.isRunning -> BackupPhase.Working
        // These hold back only new runs: the Outbox goes on sending.
        status.isSending && pause in RUN_ONLY_PAUSES -> BackupPhase.Working
        pause != null -> BackupPhase.Paused(pause)
        status.isSending -> BackupPhase.Working
        status.failedCount > 0 -> BackupPhase.Failing(status.failedCount)
        status.isAllBackedUp -> BackupPhase.UpToDate
        status.pendingCount > 0 && status.heldVideos != null -> BackupPhase.VideosHeld(status.heldVideos)
        status.pendingCount > 0 && status.backgroundRefreshOff -> BackupPhase.BackgroundRefreshOff
        status.pendingCount > 0 && status.retryAtMs != null -> BackupPhase.Retrying(status.retryAtMs)
        else -> BackupPhase.Waiting
    }
}

/** What the gallery header shows; null shows nothing. */
val BackupPhase.galleryIndicator: BackupIndicator?
    get() = if (this == BackupPhase.Off || this == BackupPhase.Paused(BackupPauseReason.SignedOut)) null else indicator

data class DeviceState(
    val hasNetwork: Boolean,
    val isUnmetered: Boolean,
    val isCharging: Boolean,
    val isBatteryLow: Boolean,
    val isLowPowerMode: Boolean,
    /** Free space on the volume exports and encrypted copies are written to; null when the OS won't say. */
    val freeStorageBytes: Long? = null,
    /** iOS `serious` or worse, Android `SEVERE` or worse: the OS is already throttling. */
    val isOverheated: Boolean = false,
    /** iOS `fair` or worse, Android `LIGHT` or worse: warm, not yet throttled. */
    val isWarm: Boolean = false,
)

/**
 * The device facts backup depends on.
 *
 * Contract for every implementation: [state] answers for the moment of the call and [libraryAccess]
 * never raises the system permission dialog. Neither one suspends for longer than a few seconds.
 * [state] fills in `freeStorageBytes`, `isOverheated` and `isWarm` on every platform that backs up; it's
 * polled every few seconds during a run, so each must be cheap. [state] and [isUnmetered] may be called from any
 * thread. [isUnmetered] reads only the network, as chat's outbox asks it on every bulk checkout; it is false with no network.
 */
interface BackupDeviceProbe {
    suspend fun state(): DeviceState

    fun libraryAccess(): LibraryAccess

    /** False once only the system's settings can widen [libraryAccess]; iOS asks only once. */
    fun canAskForLibrary(): Boolean = true

    /** True when the OS hands backup photos with their GPS removed; Android 10+ without `ACCESS_MEDIA_LOCATION`. */
    fun photoLocationsWithheld(): Boolean = false

    /** True when the OS won't launch the app in the background for backup. */
    suspend fun isBackgroundRefreshOff(): Boolean = false

    suspend fun isUnmetered(): Boolean
}

suspend fun BackupDeviceProbe.holdsBulkSends(settings: BackupSettings): Boolean = settings.wifiOnly && !isUnmetered()

/**
 * [interactive]: the user has the app open, which lifts the battery conditions but not Wi-Fi only.
 * A full or hot phone pauses every run: opening the app frees no space and cools nothing.
 */
fun backupPauseReason(settings: BackupSettings, state: DeviceState, interactive: Boolean): BackupPauseReason? = when {
    state.isPhoneStorageLow -> BackupPauseReason.PhoneStorageLow
    state.isOverheated -> BackupPauseReason.TooHot
    !state.hasNetwork -> BackupPauseReason.NoNetwork
    settings.wifiOnly && !state.isUnmetered -> BackupPauseReason.WaitingForWifi
    interactive -> null
    settings.chargingOnly && !state.isCharging -> BackupPauseReason.WaitingForCharging
    state.isLowPowerMode && !state.isCharging -> BackupPauseReason.LowPowerMode
    state.isBatteryLow && !state.isCharging -> BackupPauseReason.LowBattery
    else -> null
}

/** How many photos are hashed and prepared at once; [Full] is the most. It only slows backup: [backupPauseReason] still pauses it. */
data class BackupPace(val hash: Int, val prepare: Int) {
    companion object {
        val Full = BackupPace(hash = 3, prepare = 2)
        val OnBattery = BackupPace(hash = 2, prepare = 1)
        val Gentle = BackupPace(hash = 1, prepare = 1)
    }
}

fun backupPace(settings: BackupSettings, state: DeviceState): BackupPace = when {
    !settings.keepPhoneCool -> BackupPace.Full
    state.isWarm -> BackupPace.Gentle
    state.isCharging -> BackupPace.Full
    state.isLowPowerMode || state.isBatteryLow -> BackupPace.Gentle
    else -> BackupPace.OnBattery
}

/**
 * One of a fixed set of workers on a channel: worker [index] waits for an item only while [pace], plus [exempt] workers
 * busy with work the pace doesn't count, allows more than [index], and gets null once the channel is closed or
 * cancelled. Work already started finishes, and a worker already waiting when the pace drops takes one more item.
 */
internal class PacedChannel<T>(
    val channel: Channel<T>,
    private val pace: StateFlow<BackupPace>,
    private val exempt: StateFlow<Int> = MutableStateFlow(0),
    private val allowed: (BackupPace) -> Int,
) {
    private val closed = MutableStateFlow(false).also { flag -> channel.invokeOnClose { flag.value = true } }

    suspend fun receive(index: Int): T? {
        combine(pace, exempt, closed) { pace, exempt, closed -> closed || index < allowed(pace) + exempt }.first { it }
        return channel.receiveCatching().getOrNull()
    }
}

// Room for one large export and its encrypted copy. A guess, until a real run on a full phone says otherwise.
private const val MIN_FREE_STORAGE_BYTES = 1L * 1024 * 1024 * 1024

val DeviceState.isPhoneStorageLow: Boolean
    get() = freeStorageBytes != null && freeStorageBytes < MIN_FREE_STORAGE_BYTES

fun networkAllowsVideos(settings: BackupSettings, state: DeviceState): Boolean =
    state.isUnmetered || settings.videosOnCellular

fun backupVideosAllowed(settings: BackupSettings, state: DeviceState, interactive: Boolean): Boolean {
    return networkAllowsVideos(settings, state) && (interactive || state.isCharging)
}

// About a minute of 1080p from a phone camera: the transcode a background run can finish before the OS stops it.
const val MAX_BACKGROUND_VIDEO_BYTES = 100L * 1024 * 1024

/** The largest video, by source size, a run may start; null for no videos. */
fun largestVideoBytes(settings: BackupSettings, state: DeviceState, interactive: Boolean): Long? = when {
    !backupVideosAllowed(settings, state, interactive) -> null
    interactive -> Long.MAX_VALUE
    else -> backgroundVideoBytes(settings, state)
}

/** The largest video a background run on charge may start; null when the network rules videos out. */
fun backgroundVideoBytes(settings: BackupSettings, state: DeviceState): Long? =
    MAX_BACKGROUND_VIDEO_BYTES.takeIf { networkAllowsVideos(settings, state) }

/** A run the user asks for takes over any other: only their own run going makes asking again pointless. */
val BackupStatus.canStartBackup: Boolean get() = !userRunGoing

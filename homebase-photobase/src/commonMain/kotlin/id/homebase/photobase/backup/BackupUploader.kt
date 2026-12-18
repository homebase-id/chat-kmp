package id.homebase.photobase.backup

import id.homebase.api.sync.database.DeviceBackupAsset
import id.homebase.api.sync.database.OUTBOX_BULK_SENDING
import kotlin.time.Duration
import kotlin.uuid.Uuid

sealed interface HandOffResult {
    data object Queued : HandOffResult

    /** Already with something that outlives this process, as task [taskId]. */
    data class Sending(val taskId: Long) : HandOffResult

    /** The bytes on the device no longer match the hash; nothing was queued. */
    data object ChangedUnderUs : HandOffResult
}

/**
 * Runs the send of a photo with a clip to transcode as the run guards a video's, the whole send counted, not the
 * transcode alone; null when it stopped the app before, so the clip isn't tried.
 */
fun interface TranscodeGuard {
    suspend operator fun invoke(transcode: suspend () -> HandOffResult): HandOffResult?

    /** Called once a photo is known to have a clip, before its upload is built: throws [id.homebase.api.video.VideoWorkYieldedException] to give way now. */
    fun giveWayIfBusy() {}
}

val Unguarded = TranscodeGuard { it() }

/** Rows with the Outbox at once: those it sends and two ready behind them, so it always has the next one. */
const val MAX_OUTBOX_HANDED_OFF = OUTBOX_BULK_SENDING + 2

/**
 * Takes a HASHED asset to where it will be sent without more work from the run: the Outbox, or the
 * iOS background URLSession. Expected failures throw; the run records them against the row.
 */
interface BackupUploader {
    /** True when a result can arrive long after this run ends, so a run in the background doesn't wait for it. */
    val outlivesProcess: Boolean get() = false

    /** How many rows may be with this uploader unsettled at once. */
    val maxHandedOff: Int get() = MAX_OUTBOX_HANDED_OFF

    suspend fun handOff(row: DeviceBackupAsset, uniqueId: Uuid, transcoding: TranscodeGuard): HandOffResult

    /** Whether something is still going to send this row. False sends the row back through dedupe. */
    suspend fun stillSending(rows: Map<DeviceBackupAsset, Uuid>): Set<Uuid>

    /** Start whatever handed-off work isn't moving yet. */
    suspend fun kick()
}

/** Of the photos asked about, those the Photos drive [has], and those [deletedForGood] from its bin: neither is sent. */
data class OnServer(val has: Set<Uuid>, val deletedForGood: Set<Uuid> = emptySet()) {
    operator fun plus(other: OnServer) = OnServer(has + other.has, deletedForGood + other.deletedForGood)
}

const val DEDUPE_BATCH = 20

fun interface BackupDedupe {
    suspend fun existing(uniqueIds: List<Uuid>): OnServer
}

/** Waits out a cold background launch's credential restore; false means there's no signed-in user. */
fun interface BackupAuth {
    suspend fun awaitSignedIn(): Boolean
}

/** What keeps the Photos drive from taking new photos, or null when it is ready: today, a missing key. */
interface BackupDrive {
    /** From what this device saved, without asking the server. */
    val notReady: BackupPauseReason?

    /** Asking the server when what was saved is over a minute old; null when ready, or when it couldn't say. */
    suspend fun notReadyNow(): BackupPauseReason?

    /** Its sign-in is still there: one lost during a run fails every photo left the same way, so none is charged. */
    val signedIn: Boolean get() = true

    /** After a 401: signs the drive's app out when the server refuses its token; whether it did. */
    suspend fun signOutIfRefused(): Boolean = false

    companion object {
        val Ready = object : BackupDrive {
            override val notReady: BackupPauseReason? = null
            override suspend fun notReadyNow(): BackupPauseReason? = null
        }
    }
}

/** Arms and cancels the platform's triggers. A run re-arms them when it starts and when it ends. */
fun interface BackupScheduler {
    fun rearm(settings: BackupSettings)

    /** A run got past its checks and did its work, leaving [workLeft] for a later one. */
    fun onBackupRan(workLeft: Boolean) {}

    /**
     * Work is left and nothing is coming to run it soon: a run used up its budget having moved some, or the app
     * closed. Arranges one more run under [settings]' constraints, never more than one waiting. A platform whose
     * background runs have no time limit has nothing to do.
     */
    fun continueSoon(settings: BackupSettings, after: Duration = Duration.ZERO) {}

    /** Paused runs have kept backup from running for a day, on a platform that needs a run to say so. */
    suspend fun alertBackupStuck() {}
}

package id.homebase.photobase.backup

import id.homebase.api.client.drives.FileDecryptionException
import co.touchlab.kermit.Logger
import id.homebase.api.sync.database.DeviceBackupAsset
import id.homebase.api.sync.database.DeviceBackupWrapper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

enum class BackupState(val code: Long) {
    New(0),
    Hashed(1),
    Queued(2),
    Uploading(3),
    Done(4),
    Failed(5),
    Skipped(6),
    DeletedOnDevice(7),
}

data class LedgerCounts(
    val pending: Long,
    val inOutbox: Long,
    val uploading: Long,
    val done: Long,
    val failed: Long,
    /** Null while any row it covers has no known size, rather than an undercount. */
    val doneBytes: Long? = 0,
    val remainingBytes: Long? = 0,
) {
    val unsent: Long get() = pending + inOutbox + uploading

    /** Failed rows count: a foreground run retries them. */
    val workLeft: Boolean get() = unsent + failed > 0
}

/** The one place backup state changes, and what decides whether a photo is backed up. */
class BackupLedger(
    private val store: DeviceBackupWrapper,
    private val nowMs: () -> Long,
) {
    private val _changes = MutableStateFlow(0L)

    /** Ticks on every write, so the pipeline and the UI can wait for news instead of polling. */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    private fun changed() = _changes.update { it + 1 }

    // In memory: a process death drops them, and the next trigger finds the photos due by then.
    private val videoHoldEnds = MutableStateFlow<List<Long>>(emptyList())

    /** How long until the first photo held for other video work is due again; null when none is held. */
    fun videoHoldLeft(): Duration? {
        val now = nowMs()
        val ends = videoHoldEnds.updateAndGet { ends -> ends.filter { it > now } }
        return ends.minOrNull()?.let { (it - now).milliseconds }
    }

    // The uploader can answer before markQueued/markSending runs; the verdict waits here for it, briefly.
    private val handOffs = Mutex()
    private val earlyVerdicts = LinkedHashMap<String, Pair<Long, Verdict>>()

    private sealed interface Verdict {
        data object Started : Verdict
        data object Completed : Verdict
        data object Retrying : Verdict
        data class Dropped(val reason: String, val countsAttempt: Boolean) : Verdict
    }

    /**
     * Commits [changes] in one transaction. The caller saves the checkpoint only after this returns:
     * a crash between the two redoes the delta, and re-applying it changes nothing.
     */
    suspend fun apply(changes: DeviceChanges, onlyNewFromMs: Long?) {
        var gone = changes.deletedIds.toSet()
        var forgotten = emptySet<String>()
        var storageBack = emptyList<String>()
        var crashedLeft = emptyList<String>()
        var crashedBack = emptyList<String>()
        changes.listing?.let { listing ->
            listing.onDevice?.let { onDevice ->
                gone += store.selectAllIdsExcept(BackupState.DeletedOnDevice.code).filter { listing.checked(it) && it !in onDevice }
            }
            val unsent = store.selectIdsInStates(NOT_HANDED_OFF).filter { listing.checked(it.deviceAssetId) }
            // Outside the album choice: kept if sent, forgotten if not, so a wider choice lists it as new again.
            // One that crashed the app stays failed, or a wider choice would crash it again; marked so Retry leaves it out.
            val (inChoice, outside) = unsent.partition { it.deviceAssetId in listing.inChoice }
            forgotten = outside.filter { it.lastError !in CRASHED }.mapTo(mutableSetOf()) { it.deviceAssetId } - gone
            crashedLeft = outside.filter { it.lastError == CRASHED_PREPARING }.map { it.deviceAssetId }
            crashedBack = inChoice.filter { it.lastError == CRASHED_OUTSIDE_CHOICE }.map { it.deviceAssetId }
            storageBack = unsent.filter { it.lastError == STORAGE_OUT }.map { it.deviceAssetId }
        }
        val listedAssets = changes.assets
        // A full listing can be a whole library, so one read beats a read per asset.
        val existing = if (listedAssets.size > SINGLE_READ_LIMIT) {
            store.selectAll().associateBy { it.deviceAssetId }
        } else {
            listedAssets.mapNotNull { asset -> store.selectById(asset.id) }.associateBy { it.deviceAssetId }
        }
        var restarts = 0
        store.inTransaction {
            for (asset in listedAssets) {
                val row = existing[asset.id]
                val initial = if (onlyNewFromMs != null && asset.createdAtMs < onlyNewFromMs) BackupState.Skipped else BackupState.New
                val albums = asset.albumIds.joinToString(ALBUM_SEPARATOR)
                when {
                    row == null -> insertOrIgnore(
                        asset.id, albums, asset.mediaType.code, asset.createdAtMs, asset.modifiedAtMs, asset.sizeBytes ?: 0, initial.code,
                    )
                    row.state == BackupState.DeletedOnDevice.code ||
                        row.modifiedAt != asset.modifiedAtMs ||
                        (asset.sizeBytes != null && row.size != asset.sizeBytes) -> {
                        Logger.d(tag = TAG) { "restart ${asset.id}: modifiedAt ${row.modifiedAt}->${asset.modifiedAtMs} size ${row.size}->${asset.sizeBytes}" }
                        restarts++
                        restart(albums, asset.mediaType.code, asset.createdAtMs, asset.modifiedAtMs, asset.sizeBytes ?: 0, initial.code, asset.id)
                    }
                    row.albumIds != albums -> updateAlbums(albums, asset.id)
                }
            }
            for (id in gone - listedAssets.map { it.id }.toSet()) {
                setState(BackupState.DeletedOnDevice.code, null, 0, 0, id)
            }
            for (id in forgotten) deleteInStates(id, NOT_HANDED_OFF)
            for (id in storageBack) clearBackoffOf(id, STORAGE_OUT)
            for (id in crashedLeft) relabelError(CRASHED_OUTSIDE_CHOICE, id, CRASHED_PREPARING)
            for (id in crashedBack) relabelError(CRASHED_PREPARING, id, CRASHED_OUTSIDE_CHOICE)
        }
        if (restarts > 0) Logger.i(tag = TAG) { "restarted $restarts of ${listedAssets.size} listed" }
        changed()
    }

    /** Empty when the stored one can't be trusted for this scope, which makes the source list everything. */
    suspend fun deviceCheckpoint(albumIds: Set<String>, forceFullScan: Boolean): Map<String, String> {
        val stored = store.checkpoints()
        if (forceFullScan || stored[SCOPE_KEY].orEmpty() != scopeOf(albumIds)) return emptyMap()
        return stored.filterKeys { !it.startsWith(OWN_KEY_PREFIX) }
    }

    /** Call only after [apply] returned. */
    suspend fun saveDeviceCheckpoint(values: Map<String, String>, albumIds: Set<String>) {
        store.saveCheckpoints(values + (SCOPE_KEY to scopeOf(albumIds)))
    }

    private fun scopeOf(albumIds: Set<String>) = albumIds.sorted().joinToString(ALBUM_SEPARATOR)

    suspend fun deletionCheckDue(): Boolean {
        val last = store.checkpoints()[LAST_DELETION_CHECK_KEY]?.toLongOrNull() ?: return true
        val elapsed = nowMs() - last
        // A check saved under a clock that was later set back would otherwise hold off the next one.
        return elapsed < 0 || elapsed >= DELETION_CHECK_INTERVAL.inWholeMilliseconds
    }

    suspend fun deletionCheckRequest(): String? = store.checkpoints()[DELETION_CHECK_REQUESTED_KEY]?.takeIf { it != NO_REQUEST }

    /** Clears only the request [answered] read before listing: one pressed during the listing stays. */
    suspend fun markDeletionsChecked(answered: String?) {
        store.saveCheckpoints(mapOf(LAST_DELETION_CHECK_KEY to nowMs().toString()))
        if (answered != null) store.replaceCheckpointIfEqual(DELETION_CHECK_REQUESTED_KEY, answered, NO_REQUEST)
    }

    /** The next interactive run lists every id, whenever the last check was. */
    suspend fun requestDeletionCheck() = store.saveCheckpoints(mapOf(DELETION_CHECK_REQUESTED_KEY to Uuid.random().toString()))

    suspend fun isInitialBackupDone(): Boolean = store.checkpoints()[INITIAL_DONE_KEY] != null

    suspend fun markInitialBackupDone() = store.saveCheckpoints(mapOf(INITIAL_DONE_KEY to "1"))

    suspend fun lastSuccessMs(): Long? = store.checkpoints()[LAST_SUCCESS_KEY]?.toLongOrNull()

    suspend fun markSucceeded() = store.saveCheckpoints(mapOf(LAST_SUCCESS_KEY to nowMs().toString()))

    /** Persisted: the process can die between a background run and the next app open. */
    suspend fun markWokenInBackground() = store.saveCheckpoints(mapOf(WOKEN_IN_BACKGROUND_KEY to "1"))

    suspend fun takeWokenInBackground(): Boolean {
        val woken = store.checkpoints()[WOKEN_IN_BACKGROUND_KEY] == "1"
        if (woken) store.saveCheckpoints(mapOf(WOKEN_IN_BACKGROUND_KEY to "0"))
        return woken
    }

    suspend fun markRan() = store.saveCheckpoints(mapOf(LAST_RAN_KEY to nowMs().toString()))

    /** True at most once per [gap], across process deaths: iOS often starts a fresh process for each push. */
    suspend fun takeOtherPushWake(gap: Duration): Boolean {
        val now = nowMs()
        val last = store.checkpoints()[LAST_OTHER_PUSH_WAKE_KEY]?.toLongOrNull()
        if (last != null && now - last < gap.inWholeMilliseconds) return false
        store.saveCheckpoints(mapOf(LAST_OTHER_PUSH_WAKE_KEY to now.toString()))
        return true
    }

    /** At most once per [STUCK_AFTER]. The first answer only starts the clock, for a backup that has never run. */
    suspend fun takeStuckAlert(): Boolean {
        val stored = store.checkpoints()
        val now = nowMs()
        val lastRan = stored[LAST_RAN_KEY]?.toLongOrNull()
        if (lastRan == null) {
            markRan()
            return false
        }
        val lastAlert = stored[LAST_STUCK_ALERT_KEY]?.toLongOrNull() ?: 0
        val stuck = STUCK_AFTER.inWholeMilliseconds
        if (now - lastRan < stuck || now - lastAlert < stuck) return false
        store.saveCheckpoints(mapOf(LAST_STUCK_ALERT_KEY to now.toString()))
        return true
    }

    suspend fun due(state: BackupState, maxVideoBytes: Long?, limit: Int, newestFirst: Boolean): List<DeviceBackupAsset> =
        store.selectDue(state.code, nowMs(), maxVideoBytes, limit.toLong(), newestFirst)

    /** Whether a run that takes videos up to [maxVideoBytes] (null: none) has anything left to start on. */
    suspend fun hasPendingWithin(maxVideoBytes: Long?): Boolean =
        store.anyWithVideosUpTo(PENDING, maxVideoBytes)

    suspend fun hasPhotosDue(): Boolean = store.anyDue(PENDING, nowMs(), maxVideoBytes = null)

    /** When the first of what a run taking videos up to [maxVideoBytes] (null: none) would start on is tried again; null while any of it is due. */
    suspend fun retryAt(maxVideoBytes: Long?): Long? {
        val now = nowMs()
        if (store.anyDue(PENDING, now, maxVideoBytes)) return null
        val next = PENDING.mapNotNull { store.nextRetry(it, now, maxVideoBytes) }.minByOrNull { it.nextAttemptAt } ?: return null
        // Most runs lift this hold before they look for work, so its end isn't when the photo is tried.
        return next.nextAttemptAt.takeIf { next.lastError != NOT_ON_DEVICE }
    }

    /** Up to [batch] due rows not in [seen]. Reads past only the seen rows still due, not every row seen this run. */
    suspend fun dueExcept(state: BackupState, maxVideoBytes: Long?, batch: Int, newestFirst: Boolean, seen: Set<String>): List<DeviceBackupAsset> {
        var limit = batch
        while (true) {
            val due = due(state, maxVideoBytes, limit, newestFirst)
            val unseen = due.filter { it.deviceAssetId !in seen }
            if (unseen.size >= batch || due.size < limit) return unseen.take(batch)
            limit = batch + due.size - unseen.size
        }
    }

    suspend fun row(id: String): DeviceBackupAsset? = store.selectById(id)

    suspend fun markHashed(id: String, contentHash: String, uniqueId: Uuid, sizeBytes: Long) {
        store.markHashed(id, contentHash, uniqueId.toString(), BackupState.Hashed.code, sizeBytes)
        changed()
    }

    suspend fun markDone(id: String) {
        store.setState(id, BackupState.Done.code, null, 0, 0)
        changed()
    }

    /** True when the Outbox had already settled it, so there's nothing left to wait for. */
    suspend fun markQueued(id: String): Boolean = handOffs.withLock {
        val row = row(id)
        store.setState(id, BackupState.Queued.code, null, row?.attempts ?: 0, 0)
        val early = row?.uniqueId?.let { takeEarlyVerdict(it) }
        early?.let { apply(Uuid.parse(row.uniqueId!!), it) }
        changed()
        early != null && early != Verdict.Started
    }

    suspend fun markSkipped(id: String, reason: String) {
        store.setState(id, BackupState.Skipped.code, reason, 0, 0)
        changed()
    }

    /** Prepares of [uniqueId] that started and never ended: the process died in them. */
    suspend fun unfinishedPrepares(uniqueId: Uuid): Long = store.prepareStarts(uniqueId.toString())

    suspend fun prepareStarting(uniqueId: Uuid) = store.countPrepareStart(uniqueId.toString())

    suspend fun prepareUncounted(uniqueId: Uuid) = store.uncountPrepareStart(uniqueId.toString())

    suspend fun prepareEnded(uniqueId: Uuid) = store.clearPrepareStart(uniqueId.toString())

    /** Opening the app leaves it failed; only Retry on the status screen tries it again. */
    suspend fun markCrashedPreparing(id: String) {
        store.setState(id, BackupState.Failed.code, CRASHED_PREPARING, MAX_ATTEMPTS.toLong(), 0)
        changed()
    }

    /** The bytes changed between hashing and encrypting: start over, never upload new bytes under the old id. */
    suspend fun markChangedUnderUs(id: String) {
        store.setState(id, BackupState.New.code, "changed while backing up", 0, 0)
        changed()
    }

    /** Keeps the row where it is, backed off. After too many attempts it's FAILED, until a foreground run or the user retries it. */
    suspend fun recordFailure(row: DeviceBackupAsset, reason: String) {
        val attempts = row.attempts + 1
        val state = if (attempts >= MAX_ATTEMPTS) BackupState.Failed.code else row.state
        store.setState(row.deviceAssetId, state, reason, attempts, nowMs() + backoff(attempts).inWholeMilliseconds)
        changed()
    }

    /** Counts no attempt. Backed off so these photos can't use up every short window ahead of ones on the phone. */
    suspend fun deferUntilOnDevice(row: DeviceBackupAsset) {
        val retryAt = nowMs() + NOT_ON_DEVICE_RETRY.inWholeMilliseconds
        Logger.d(tag = TAG) { "held ${row.deviceAssetId}: $NOT_ON_DEVICE, until $retryAt" }
        store.setState(row.deviceAssetId, row.state, NOT_ON_DEVICE, row.attempts, retryAt)
        changed()
    }

    /** Counts no attempt. Unlike [deferUntilOnDevice], a run that may download doesn't clear it: no download brings a card back. */
    suspend fun deferUntilStorageBack(row: DeviceBackupAsset) {
        store.setState(row.deviceAssetId, row.state, STORAGE_OUT, row.attempts, nowMs() + NOT_ON_DEVICE_RETRY.inWholeMilliseconds)
        changed()
    }

    /** Counts no attempt: the video was fine, and something a person sent went first. */
    suspend fun deferForOtherVideoWork(row: DeviceBackupAsset) {
        val retryAt = nowMs() + VIDEO_YIELD_RETRY.inWholeMilliseconds
        Logger.i(tag = TAG) { "held ${row.deviceAssetId}: gave way to other video work, until $retryAt" }
        store.setState(row.deviceAssetId, row.state, row.lastError, row.attempts, retryAt)
        videoHoldEnds.update { it + retryAt }
        changed()
    }

    /** Counts no attempt: an unreachable server says nothing about the photos. */
    suspend fun deferForOutage(rows: List<DeviceBackupAsset>, reason: String) {
        val retryAt = nowMs() + OUTAGE_RETRY.inWholeMilliseconds
        Logger.d(tag = TAG) { "held ${rows.size} for the outage until $retryAt: ${rows.joinToString { it.deviceAssetId }}" }
        for (row in rows) store.setState(row.deviceAssetId, row.state, reason, row.attempts, retryAt)
        changed()
    }

    suspend fun clearNotOnDeviceDeferrals() = store.clearBackoffForReason(NOT_ON_DEVICE)

    suspend fun markSending(uniqueId: Uuid, taskId: Long) = handOffs.withLock {
        store.setUploadTask(uniqueId.toString(), BackupState.Uploading.code, taskId)
        takeEarlyVerdict(uniqueId.toString())?.let { apply(uniqueId, it) }
        changed()
    }

    suspend fun onOutboxStarted(uniqueId: Uuid) = verdict(uniqueId, Verdict.Started)

    suspend fun onOutboxCompleted(uniqueId: Uuid) = verdict(uniqueId, Verdict.Completed)

    /** Until the Outbox starts it again on its own backoff, the row takes no send slot. */
    suspend fun onOutboxRetrying(uniqueId: Uuid) = verdict(uniqueId, Verdict.Retrying)

    /** A drop never loses a photo: back to HASHED with a backoff, or FAILED once its attempts are used up. */
    suspend fun onOutboxDropped(uniqueId: Uuid, reason: String, countsAttempt: Boolean = true) =
        verdict(uniqueId, Verdict.Dropped(reason, countsAttempt))

    private suspend fun verdict(uniqueId: Uuid, verdict: Verdict) = handOffs.withLock {
        val rows = store.selectByUnique(uniqueId.toString())
        if (rows.none { it.state in IN_OUTBOX } && rows.any { it.state == BackupState.Hashed.code }) {
            earlyVerdicts.remove(uniqueId.toString())
            earlyVerdicts[uniqueId.toString()] = nowMs() to verdict
            while (earlyVerdicts.size > MAX_EARLY_VERDICTS) earlyVerdicts.remove(earlyVerdicts.keys.first())
        } else {
            apply(uniqueId, verdict)
        }
        changed()
    }

    private fun takeEarlyVerdict(uniqueId: String): Verdict? {
        val (at, verdict) = earlyVerdicts.remove(uniqueId) ?: return null
        return verdict.takeIf { nowMs() - at <= EARLY_VERDICT_LIFETIME.inWholeMilliseconds }
    }

    private suspend fun apply(uniqueId: Uuid, verdict: Verdict) {
        val id = uniqueId.toString()
        when (verdict) {
            Verdict.Started -> store.setStateOfUnique(id, listOf(BackupState.Queued.code), BackupState.Uploading.code, null, 0, 0)
            Verdict.Completed -> {
                store.selectByUnique(id).forEach {
                    Logger.i(tag = "BackupLag") { "lagMs=${nowMs() - it.createdAt} mediaType=${it.mediaType}" }
                }
                store.setStateOfUnique(id, IN_OUTBOX, BackupState.Done.code, null, 0, 0)
            }
            Verdict.Retrying -> store.setStateOfUnique(id, IN_OUTBOX, BackupState.Queued.code, OUTBOX_RETRYING, 0, 0)
            is Verdict.Dropped -> applyDrop(id, verdict.reason, verdict.countsAttempt)
        }
    }

    private suspend fun applyDrop(uniqueId: String, reason: String, countsAttempt: Boolean) {
        val added = if (countsAttempt) 1L else 0L
        val attempts = (store.selectByUnique(uniqueId).maxOfOrNull { it.attempts } ?: 0) + added
        val state = if (attempts >= MAX_ATTEMPTS) BackupState.Failed else BackupState.Hashed
        store.setStateOfUnique(
            uniqueId,
            IN_OUTBOX,
            state.code,
            reason,
            nowMs() + backoff(attempts).inWholeMilliseconds,
            added,
        )
    }

    suspend fun rowsInOutbox(): List<DeviceBackupAsset> = store.selectInStates(IN_OUTBOX)

    suspend fun clear() {
        handOffs.withLock { earlyVerdicts.clear() }
        store.deleteAll()
        changed()
    }

    /** Photos an older version marked failed for a missing drive key go back to pending. */
    suspend fun requeueMissingKey() {
        val requeued = store.requeueFailedByErrorPrefix(
            BackupState.Failed.code, BackupState.New.code, BackupState.Hashed.code, FileDecryptionException.NoDriveKey.MESSAGE_PREFIX,
        )
        if (requeued > 0) changed()
    }

    /** [alsoCrashed]: the user asked, so what ended the app gets another go too, with its count reset. */
    suspend fun requeueFailed(alsoCrashed: Boolean = false) {
        if (alsoCrashed) store.clearAllPrepareStarts()
        val keep = if (alsoCrashed) listOf(CRASHED_OUTSIDE_CHOICE) else CRASHED
        store.requeueFailed(BackupState.Failed.code, BackupState.New.code, BackupState.Hashed.code, keep)
        changed()
    }

    /** Done is only what the phone remembers: this sends the Done rows in [inChoice] back through the server check. */
    suspend fun recheckDone(inChoice: Set<String>) {
        val done = store.selectIdsInStates(listOf(BackupState.Done.code)).map { it.deviceAssetId }.filter { it in inChoice }
        store.inTransaction {
            for (id in done) recheckDone(BackupState.New.code, BackupState.Hashed.code, id, BackupState.Done.code)
        }
        changed()
    }

    suspend fun handedOffCount(): Long = store.countInStates(IN_OUTBOX)

    suspend fun uploadingCount(): Long = store.countInStates(listOf(BackupState.Uploading.code))

    suspend fun sendingCount(): Long = store.countSending(IN_OUTBOX, OUTBOX_RETRYING)

    suspend fun counts(): LedgerCounts {
        val totals = store.statusByState().associateBy { it.state }
        fun count(state: BackupState) = totals[state.code]?.assets ?: 0
        fun bytes(states: List<BackupState>): Long? {
            val rows = states.mapNotNull { totals[it.code] }
            return if (rows.any { it.unknownSizes > 0 }) null else rows.sumOf { it.bytes }
        }
        return LedgerCounts(
            pending = count(BackupState.New) + count(BackupState.Hashed),
            inOutbox = count(BackupState.Queued),
            uploading = count(BackupState.Uploading),
            done = count(BackupState.Done),
            // Outside the album choice it isn't part of the backup: no failure to show, and no work left.
            failed = count(BackupState.Failed) - store.countWithError(BackupState.Failed.code, CRASHED_OUTSIDE_CHOICE),
            doneBytes = bytes(listOf(BackupState.Done)),
            remainingBytes = bytes(listOf(BackupState.New, BackupState.Hashed, BackupState.Queued, BackupState.Uploading)),
        )
    }

    suspend fun failures(limit: Int): List<BackupFailure> =
        store.selectFailures(BackupState.Failed.code, CRASHED_OUTSIDE_CHOICE, limit.toLong()).map { BackupFailure(it.deviceAssetId, it.lastError.orEmpty()) }

    companion object {
        fun albumIdsOf(row: DeviceBackupAsset): List<String> = row.albumIds.split(ALBUM_SEPARATOR).filter { it.isNotEmpty() }

        private const val ALBUM_SEPARATOR = "\n"
        private const val SINGLE_READ_LIMIT = 500
        const val MAX_ATTEMPTS = 10
        private const val NOT_ON_DEVICE = "not on this device"
        private const val STORAGE_OUT = "its storage isn't there"
        const val CRASHED_PREPARING = "the app stopped while preparing it"
        const val CRASHED_OUTSIDE_CHOICE = "the app stopped while preparing it; its album isn't chosen now"
        private val CRASHED = listOf(CRASHED_PREPARING, CRASHED_OUTSIDE_CHOICE)
        private val NOT_ON_DEVICE_RETRY = 6.hours
        private val VIDEO_YIELD_RETRY = 1.minutes
        private val OUTAGE_RETRY = 5.minutes
        private val DELETION_CHECK_INTERVAL = 24.hours
        private const val OUTBOX_RETRYING = "waiting for the Outbox to retry"
        private const val OWN_KEY_PREFIX = "photobase."
        private const val INITIAL_DONE_KEY = "${OWN_KEY_PREFIX}initialBackupDone"
        private const val SCOPE_KEY = "${OWN_KEY_PREFIX}albumScope"
        private const val LAST_SUCCESS_KEY = "${OWN_KEY_PREFIX}lastSuccessMs"
        private const val LAST_RAN_KEY = "${OWN_KEY_PREFIX}lastRanMs"
        private const val LAST_OTHER_PUSH_WAKE_KEY = "${OWN_KEY_PREFIX}lastOtherPushWakeMs"
        private const val LAST_STUCK_ALERT_KEY = "${OWN_KEY_PREFIX}lastStuckAlertMs"
        private const val LAST_DELETION_CHECK_KEY = "${OWN_KEY_PREFIX}lastDeletionCheckMs"
        private const val DELETION_CHECK_REQUESTED_KEY = "${OWN_KEY_PREFIX}deletionCheckRequested"
        private const val NO_REQUEST = "0"
        private const val WOKEN_IN_BACKGROUND_KEY = "${OWN_KEY_PREFIX}wokenInBackground"
        private const val TAG = "BackupLedger"
        val STUCK_AFTER: Duration = 24.hours
        private val FIRST_RETRY: Duration = 1.minutes
        private val LONGEST_RETRY: Duration = 6.hours
        private const val MAX_EARLY_VERDICTS = 64
        private val EARLY_VERDICT_LIFETIME = 1.minutes
        private val IN_OUTBOX = listOf(BackupState.Queued.code, BackupState.Uploading.code)
        private val NOT_HANDED_OFF = listOf(BackupState.New.code, BackupState.Hashed.code, BackupState.Failed.code)
        private val PENDING = listOf(BackupState.New.code, BackupState.Hashed.code)

        fun backoff(attempts: Long): Duration {
            val doublings = (attempts - 1).coerceIn(0, 20).toInt()
            return (FIRST_RETRY * (1L shl doublings).toDouble()).coerceAtMost(LONGEST_RETRY)
        }
    }
}

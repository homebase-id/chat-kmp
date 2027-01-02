package id.homebase.api.sync.database

import id.homebase.api.client.drives.query.WaitingOnOwnPeerSend
import id.homebase.api.client.causes
import id.homebase.api.client.drives.isMissingDriveKey
import id.homebase.api.youauth.AppNotSignedIn
import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.files.DeleteFilesByGroupIdOutboxRequest
import id.homebase.api.client.FailureKind
import id.homebase.api.client.lostConnection
import id.homebase.api.client.serverReason
import id.homebase.api.client.isTransientNetworkFailure
import id.homebase.api.client.storage.StorageQuota
import id.homebase.api.client.storageFullOrNull
import id.homebase.api.client.drives.files.DeleteLocalFilesByFileIdRequest
import id.homebase.api.client.drives.files.DeleteFileOverPeerRequest
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.SendReadReceiptByFileIdsOutboxRequest
import id.homebase.api.client.drives.files.reactions.SetReactionsOutboxRequest
import id.homebase.api.client.drives.files.reactions.ToggleReactionOutboxRequest
import id.homebase.api.client.notifications.CancelScheduledPushRequest
import id.homebase.api.client.notifications.ScheduledPushOutboxUploader
import id.homebase.api.client.notifications.SchedulePushNotificationRequest
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UpdateFileOverPeerRequest
import id.homebase.api.client.drives.upload.UpdateLocalAppdataContentOutboxRequest
import id.homebase.api.client.drives.upload.UpdateLocalMetadataTagsOutboxRequest
import id.homebase.api.client.drives.upload.TagUntouchedFileOutboxRequest
import id.homebase.api.client.drives.upload.hlsScratchDir
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.drives.upload.cleanupHlsScratch
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.safeDeleteRecursively
import id.homebase.api.file.systemFileSystem
import okio.FileSystem
import okio.Path.Companion.toPath
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.coroutines.supervisedScope
import id.homebase.api.crypto.toUtf8ByteArray
import id.homebase.api.platform.BackgroundExecutionAssertion
import id.homebase.api.platform.beginBackgroundExecutionAssertion
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.serialization.OutboxSerializer
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.*
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** What the outbox keeps of an attempt's exception, which could hold on to the engine's request. */
data class UploadFailure(
    val kind: FailureKind,
    val lostConnection: Boolean,
    val serverReason: String?,
    /** The whole error, for the log and bug reports: never shown. */
    val details: String,
) {
    companion object {
        fun of(e: Throwable) = UploadFailure(FailureKind.of(e), e.lostConnection(), e.serverReason(), e.causes().joinToString("\n"))
    }
}

/** Rows at or above this are bulk work, like photo backup: they never take the last upload slot, so they can't hold up a message. */
const val OUTBOX_BULK_PRIORITY = 1000L

const val OUTBOX_BULK_SENDING = 2

interface OutboxUploader {
    suspend fun upload(outboxRecord: Outbox, eventBus: EventBus): Unit
}

private fun uploadTypeName(t: Long): String = when (t) {
    DriveOutboxUploader.UploadNewFile -> "UploadNewFile"
    DriveOutboxUploader.UploadNewFileOverPeer -> "UploadNewFileOverPeer"
    DriveOutboxUploader.UpdateFile -> "UpdateFile"
    DriveOutboxUploader.DeleteFile -> "DeleteFile"
    DriveOutboxUploader.UpdateLocalMetadataTags -> "UpdateLocalMetadataTags"
    DriveOutboxUploader.UpdateLocalMetadataContent -> "UpdateLocalMetadataContent"
    DriveOutboxUploader.SendReadReceiptByFileIds -> "SendReadReceiptByFileIds"
    DriveOutboxUploader.ToggleReaction -> "ToggleReaction"
    DriveOutboxUploader.DeleteFilesByGroupId -> "DeleteFilesByGroupId"
    DriveOutboxUploader.SetReactions -> "SetReactions"
    DriveOutboxUploader.TransformKeyHeaders -> "TransformKeyHeaders"
    DriveOutboxUploader.TagUntouchedFile -> "TagUntouchedFile"
    DriveOutboxUploader.UpdateFileOverPeer -> "UpdateFileOverPeer"
    DriveOutboxUploader.DeleteFileOverPeer -> "DeleteFileOverPeer"
    else -> "Unknown"
}

private fun Long.isCreate() =
    this == DriveOutboxUploader.UploadNewFile || this == DriveOutboxUploader.UploadNewFileOverPeer

private fun Outbox.uploadTypeLabel(): String = "${uploadTypeName(uploadType)}($uploadType)"

/**
 * True when enqueuing [incomingUploadType] over an existing pending
 * [existingUploadType] would strand a not-yet-sent create. An `UpdateFile`
 * must not replace a pending `UploadNewFile`: the two share
 * `(driveId, uniqueId)`, so the replace deletes the create that never reached
 * the server, and the update then fails permanently ("Could not find file with
 * uniqueId") — losing the message. The caller must instead re-enqueue the edit
 * AS a create (see `ChatMessageSenderService.updateMessage`). Pure + testable.
 */
internal fun wouldStrandPendingCreate(existingUploadType: Long?, incomingUploadType: Long): Boolean =
    incomingUploadType == DriveOutboxUploader.UpdateFile &&
        existingUploadType == DriveOutboxUploader.UploadNewFile

/**
 * Outcome of [OutboxSync.tryEnqueue]/[OutboxSync.replaceEnqueue]. Replaces the
 * old Boolean, whose `false` collapsed three very different situations —
 * a benign UNIQUE(driveId, uniqueId) collision ("already queued, fine"), the
 * strand guard refusing a downgrade, and a real DB failure ("this request is
 * silently lost") — leaving callers to guess which one happened.
 */
sealed interface EnqueueResult {
    /** The request is durably queued. */
    data object Enqueued : EnqueueResult

    /** A row for this (driveId, uniqueId) is already pending — the UNIQUE
     *  constraint rejected the insert. Usually benign: the queued request will
     *  be sent. Use [OutboxSync.replaceEnqueue] when the new request should
     *  supersede it. Also what replaceEnqueue answers a change over peer to a file whose delete is pending. */
    data object AlreadyQueued : EnqueueResult

    /** replaceEnqueue refused to replace a pending `UploadNewFile` with an
     *  `UpdateFile` — that would strand the un-sent create (see
     *  [wouldStrandPendingCreate]). Re-enqueue the edit AS a create instead. */
    data object WouldStrandCreate : EnqueueResult

    /** The insert failed for a reason other than the UNIQUE constraint — the
     *  request was NOT queued and will not be sent. */
    data class Failed(val cause: Throwable) : EnqueueResult
}

/** True only for [EnqueueResult.Enqueued] — exactly the old Boolean `true`. */
val EnqueueResult.enqueued: Boolean get() = this == EnqueueResult.Enqueued

/**
 * Outcome of [OutboxSync.cancelPending]. Replaces callers reaching into the
 * raw outbox table (`selectByDriveAndUnique` + unconditional `deleteBy`) —
 * which silently "cancelled" rows whose upload was already running.
 */
sealed interface CancelOutcome {
    /** A queued `UploadNewFile` was removed — the create never reached the
     *  server, so there is nothing to delete remotely. */
    data object CancelledCreate : CancelOutcome

    /** A queued non-create row (edit, delete, …) was removed. */
    data object Cancelled : CancelOutcome

    /** A worker currently holds the row: the upload is running and CANNOT be
     *  stopped by deleting the row. Nothing was changed. [isCreate] tells the
     *  caller whether the in-flight request is the file's create. */
    data class InFlight(val isCreate: Boolean) : CancelOutcome

    /** No row for (driveId, uniqueId) — already sent, dropped, or never queued. */
    data object NothingPending : CancelOutcome

    /** [OutboxSync.stopUpload] stopped a running upload and removed its row; the server may still have taken it. */
    data object Stopped : CancelOutcome
}

class OutboxSync(
    private val databaseManager: DatabaseManager,
    private val uploader: OutboxUploader,
    private val eventBus: EventBus,
    scope: CoroutineScope? = null,
    private val beginBackgroundAssertion: () -> BackgroundExecutionAssertion =
        { beginBackgroundExecutionAssertion("outbox-drain") },
    private val storageQuota: StorageQuota? = null,
    private val fileSystem: FileSystem = systemFileSystem,
) {
    // The threads use the DB & Network, so we use the IO dispatcher
    private val scope = scope ?: supervisedScope("outbox-sync", ioDispatcher)
    private val _online = MutableStateFlow(false)

    /** Whether the outbox is currently allowed to send (the connection is up).
     *  When false, queued items can't even attempt — Message Info shows
     *  "waiting for connection" rather than a meaningless backoff countdown. */
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private val isOnline get() = _online.value

    fun setOnline(online: Boolean) {
        _online.value = online
    }

    fun isCurrentlyOnline(): Boolean = isOnline

    private val MAX_SENDING_THREADS = OUTBOX_BULK_SENDING + 1
    private val HOLD_CHECK_TIMEOUT = 5.seconds
    private val BASE_DELAY_SECONDS = 30L        // first retry after 30s
    private val MAX_DELAY_SECONDS = 14400L      // 4 hours cap
    private val MAX_RETRIES = MAX_ATTEMPTS      // ~48 hours total
    private val semaphore = Semaphore(MAX_SENDING_THREADS)
    private val activeThreads = atomic(0)
    private val bulkInFlight = atomic(0)
    private val _nonBulkInFlight = MutableStateFlow(0)

    /** Rows below [OUTBOX_BULK_PRIORITY] uploading now: someone's message, photo or video on its way. */
    val nonBulkInFlight: StateFlow<Int> = _nonBulkInFlight.asStateFlow()

    private val totalSent = atomic(0)
    private val counterMutex = Mutex()

    private val checkoutMutex = Mutex()

    private class RunningUpload(val job: CompletableJob, val isCreate: Boolean) {
        val released = CompletableDeferred<Unit>()
        var stopRequested = false
        var stopped = false
    }

    // Registered under checkoutMutex together with the checkout, so a checked-out row missing here has no worker in this process.
    private val runningUploads = HashMap<Pair<Uuid, Uuid>, RunningUpload>()
    private val latestWriteMutex = Mutex()

    // Held for as long as any worker is draining, so iOS doesn't suspend the process
    // mid-POST (#1467). Only ever touched under counterMutex, alongside the
    // Started/Completed events that mark the same 0↔1 worker transitions.
    private var backgroundAssertion: BackgroundExecutionAssertion? = null

    /** True keeps bulk rows queued, without spending a retry. An upload already under way isn't recalled. */
    var holdBulkSends: (suspend () -> Boolean)? = null

    // The send() function spawns a thread when it acquires the lock.
    // Then send() returns true if it begins processing in a thread, and false if
    // another thread is already processing.
    // Then the call immediately knows if a worker thread has been spawned.
    //
    /**
     * @param force bypass the offline gate for THIS drain only (#987): a background push wake
     *   has provably-working network but the websocket never connects, so [isOnline] stays
     *   false and enqueued rows would otherwise sit until the next foreground WS connect.
     *   [isOnline] itself is NOT touched (the connection coordinator owns it), and every
     *   internal re-entry (the post-backoff re-kick below, the parallel-worker spawn in
     *   [outboxSend]) calls plain send() — so the bypass never outlives the wake. A failed
     *   attempt on a genuinely dead network takes the normal checkInFailed backoff.
     */
    @OptIn(DelicateCoroutinesApi::class)
    suspend fun send(force: Boolean = false): Boolean {
        if (!isOnline && !force) {
            Logger.d("OutboxSync: send() skipped — offline")
            return false
        }
        if (force && !isOnline) {
            Logger.i("OutboxSync: send(force=true) — bypassing offline gate (push wake); isOnline stays false")
        }
        if (!semaphore.tryAcquire()) {
            return false
        }

        // Counted with its permit, not once it runs: a worker waiting to start must keep the pass from reading as Completed.
        activeThreads.incrementAndGet()
        // ATOMIC and NonCancellable: a worker cancelled before it starts must still reach the finally that counts it out.
        scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                // Every worker, not only the one that counted from 0: none may upload before the pass holds its assertion.
                withContext(NonCancellable) {
                    counterMutex.withLock {
                        if (backgroundAssertion == null) {
                            backgroundAssertion = beginBackgroundAssertion()
                            eventBus.emit(BackendEvent.OutboxEvent.Started)
                        }
                    }
                }
                outboxSend()
            } finally {
                // After loop, check if this is the final thread
                var nextSend: UnixTimeUtc? = null
                // NonCancellable: a cancelled worker that skipped this would keep its permit and count forever.
                try {
                    withContext(NonCancellable) {
                        // Held rows have no next time: waking for them would find nothing to check out, over and over.
                        val held = try {
                            holdsBulkSends()
                        } catch (e: Exception) {
                            Logger.w(throwable = e) { "OutboxSync: bulk hold check failed; holding bulk rows" }
                            true
                        }
                        val nextBelowPriority = if (held) OUTBOX_BULK_PRIORITY else Long.MAX_VALUE
                        counterMutex.withLock {
                            if (activeThreads.decrementAndGet() == 0) {
                                // Before nextScheduled()/emit, and before the backoff sleep
                                // below: nothing is uploading any more, so keeping the OS
                                // window open past here is pure cost.
                                backgroundAssertion?.end()
                                backgroundAssertion = null
                                val n = totalSent.getAndSet(0)
                                nextSend = databaseManager.outbox.nextScheduled(nextBelowPriority)
                                eventBus.emit(BackendEvent.OutboxEvent.Completed(n))
                            }
                        }
                    }
                } finally {
                    semaphore.release()
                }
                if (nextSend != null) {
                    val delay = nextSend!!.milliseconds - UnixTimeUtc.now().milliseconds
                    delay(delay) // Put the thread to sleep
                    currentCoroutineContext().ensureActive() // delay() of a due row returns without checking
                    send()
                }
            }
        }
        return true
    }

    // Everything else first and outside the hold check, so a slow check can never delay a chat message.
    private suspend fun checkoutNext(): Pair<Outbox, RunningUpload>? {
        if (holdBulkSends == null) return checkoutRunning { checkoutWithinBulkSlots() }
        checkoutRunning { databaseManager.outbox.checkout(belowPriority = OUTBOX_BULK_PRIORITY) }?.let { return it }
        if (holdsBulkSends()) return null
        return checkoutRunning { checkoutWithinBulkSlots() }
    }

    private suspend fun checkoutRunning(checkout: suspend () -> Outbox?): Pair<Outbox, RunningUpload>? {
        val worker = currentCoroutineContext()[Job]
        return checkoutMutex.withLock {
            checkout()?.let { row ->
                row to RunningUpload(SupervisorJob(worker), row.uploadType.isCreate()).also { runningUploads[row.driveId to row.uniqueId] = it }
            }
        }
    }

    // An unanswered check holds: a Wi-Fi-only backup must not start on cellular because the check is stuck.
    private suspend fun holdsBulkSends(): Boolean {
        val hold = holdBulkSends ?: return false
        return withTimeoutOrNull(HOLD_CHECK_TIMEOUT) { hold() } ?: true
    }

    private suspend fun checkoutWithinBulkSlots(): Outbox? =
        databaseManager.outbox.checkout(
            belowPriority = if (bulkInFlight.value >= OUTBOX_BULK_SENDING) OUTBOX_BULK_PRIORITY else Long.MAX_VALUE,
        )?.also { if (it.priority >= OUTBOX_BULK_PRIORITY) bulkInFlight.incrementAndGet() }

    private suspend fun outboxSend() {
        while (true) {
            Logger.i("Popping Outbox")

            val (outboxRecord, running) = checkoutNext() ?: run {
                Logger.i("No more items in outbox")
                return
            }

            var releasesBefore = emptyMap<String, Int>()
            // Nothing that suspends between the checkout and this try: its finally is what releases [running].
            try {
                if (outboxRecord.priority < OUTBOX_BULK_PRIORITY) _nonBulkInFlight.update { it + 1 }
                // Doesn't matter if it's not fully thread safe, semaphore ultimate guard
                if (activeThreads.value < MAX_SENDING_THREADS)
                    this.send() // Try to spawn a thread for parallel outbox processing

                // Releases so far: one more of what it waits for by its check-in means that sign-in landed meanwhile.
                releasesBefore = lastErrorMutex.withLock { signInReleases.toMap() }
                // This row is now genuinely in flight on this worker — record its
                // checkout stamp as live so Message Info can tell "uploading" from
                // a dead zombie without guessing at elapsed time.
                markCheckoutLive(outboxRecord.checkOutStamp)
                // We sent the item, send an event
                emitFor(outboxRecord,
                    BackendEvent.OutboxEvent.ItemStarted(
                        outboxRecord.driveId,
                        outboxRecord.uniqueId
                    )
                )
                Logger.i("OutboxSync: sending uniqueId=${outboxRecord.uniqueId} uploadType=${outboxRecord.uploadTypeLabel()} driveId=${outboxRecord.driveId} attempt=${outboxRecord.checkOutCount + 1}")

                val stopped = try {
                    withContext(running.job) { uploader.upload(outboxRecord, eventBus) }
                    false
                } catch (e: Throwable) {
                    // Whatever the engine throws for an aborted request; the worker itself must still be running.
                    if (!running.job.isCancelled || !currentCoroutineContext().isActive) throw e
                    true
                }
                if (stopped) {
                    Logger.i("OutboxSync: upload stopped uniqueId=${outboxRecord.uniqueId} uploadType=${outboxRecord.uploadTypeLabel()}")
                    databaseManager.outbox.deleteByRowId(outboxRecord.rowId)
                    clearLastUploadError(outboxRecord.driveId, outboxRecord.uniqueId)
                    deleteEndedRowFiles(outboxRecord)
                    emitFor(outboxRecord, BackendEvent.OutboxEvent.ItemStopped(outboxRecord.driveId, outboxRecord.uniqueId))
                    running.stopped = true
                    continue
                }

                // if successful we remove it from the database
                databaseManager.outbox.deleteByRowId(outboxRecord.rowId)
                // driveId included so a location-drive completion is directly greppable (#988).
                Logger.i("OutboxSync: completed uniqueId=${outboxRecord.uniqueId} uploadType=${outboxRecord.uploadTypeLabel()} driveId=${outboxRecord.driveId}")

                // We sent the item, send an event
                emitFor(outboxRecord,
                    BackendEvent.OutboxEvent.ItemCompleted(
                        outboxRecord.driveId,
                        outboxRecord.uniqueId
                    )
                )
                clearLastUploadError(outboxRecord.driveId, outboxRecord.uniqueId)
                totalSent.incrementAndGet()
            } catch (e: CancellationException) {
                // Worker scope cancelled (logout, shutdown) — not an upload
                // failure. Don't classify, don't checkInFailed, don't emit
                // failure events: the row stays checked out and the next
                // start's clearCheckedOut recovers it, exactly like an app
                // kill. Without this rethrow the catch below would record a
                // bogus failed attempt (it only avoids that today because its
                // first suspension point happens to rethrow cancellation).
                throw e
            } catch (e: Exception) {
                val failure = UploadFailure.of(e)
                // Connectivity circuit-breaker (#987): no network reaching the server means
                // every remaining row would fail identically — check THIS row back in
                // WITHOUT charging an attempt (a hopeless offline probe must not burn the
                // ~48h MAX_RETRIES budget toward a permanent drop; before forced drains,
                // offline rows were never attempted at all) and abort the whole drain pass.
                // The next drain (WS connect, next wake, backoff re-kick) re-probes. Uses
                // the same isTransientNetworkFailure classifier as the crash handlers —
                // HTTP-response exceptions (server reached) never match, so poison rows
                // still take the charged path below and eventually drop.
                if (e.isTransientNetworkFailure()) {
                    Logger.w(
                        "OutboxSync: network unreachable — uniqueId=${outboxRecord.uniqueId} " +
                            "checked back in uncharged (attempt count stays ${outboxRecord.checkOutCount}); aborting drain pass",
                        e,
                    )
                    checkedInOrGone(
                        outboxRecord,
                        databaseManager.outbox.checkInUncharged(outboxRecord.checkOutStamp!!, UnixTimeUtc.now().addSeconds(BASE_DELAY_SECONDS).milliseconds),
                    )
                    recordLastUploadError(outboxRecord.driveId, outboxRecord.uniqueId, failure)
                    emitFor(outboxRecord,
                        BackendEvent.OutboxEvent.ItemFailed(
                            outboxRecord.driveId,
                            outboxRecord.uniqueId
                        )
                    )
                    emitFor(outboxRecord, BackendEvent.OutboxEvent.Failed(e.message ?: "Network unreachable"))
                    break // the finally below runs markCheckoutDone
                }

                // Storage full: the row stays (dropping would lose the message) and is not charged,
                // since it lasts until files are deleted, far past the backoff budget. It waits out
                // the server's Retry-After instead of re-uploading the same bytes on the backoff.
                val storageFull = e.storageFullOrNull()
                if (storageFull != null) {
                    val waitSeconds = storageFull.retryAfter?.inWholeSeconds ?: STORAGE_FULL_RETRY_SECONDS
                    Logger.w(
                        "OutboxSync: storage full — uniqueId=${outboxRecord.uniqueId} " +
                            "uploadType=${outboxRecord.uploadTypeLabel()} checked back in uncharged, retry in $waitSeconds s: ${failure.details}"
                    )
                    checkedInOrGone(
                        outboxRecord,
                        databaseManager.outbox.checkInUncharged(outboxRecord.checkOutStamp!!, UnixTimeUtc.now().addSeconds(waitSeconds).milliseconds),
                    )
                    recordLastUploadError(outboxRecord.driveId, outboxRecord.uniqueId, failure)
                    // Messages chained on it for ordering go on without it: a held photo must not hold back the
                    // texts after it, which the server still takes
                    databaseManager.outbox.repointNewFilesQueuedBehind(
                        outboxRecord.uniqueId,
                        skipStorageFullHolds(outboxRecord.uniqueId),
                        DriveOutboxUploader.UploadNewFile,
                    )
                    storageQuota?.reportStorageFull()
                    emitFor(outboxRecord,BackendEvent.OutboxEvent.ItemFailed(outboxRecord.driveId, outboxRecord.uniqueId))
                    emitFor(outboxRecord, BackendEvent.OutboxEvent.Failed(e.message ?: "Storage full"))
                    continue
                }

                // Waits on our own server delivering an earlier send of the same file, however long its owner is away.
                e.causes().firstNotNullOfOrNull { it as? WaitingOnOwnPeerSend }?.let { waiting ->
                    val at = maxOf(waiting.nextAttempt ?: 0L, UnixTimeUtc.now().addSeconds(BASE_DELAY_SECONDS).milliseconds)
                    Logger.i("OutboxSync: ${e.message} — uniqueId=${outboxRecord.uniqueId} checked back in uncharged")
                    checkedInOrGone(outboxRecord, databaseManager.outbox.checkInUncharged(outboxRecord.checkOutStamp!!, at))
                    continue
                }

                // A private drive this device has no key for yet, or a mini-app not signed in here: it waits,
                // uncharged, until the device signs in again, however long that takes. Charged, the row would drop after ~48h.
                if (e.isMissingDriveKey() || e.causes().any { it is AppNotSignedIn }) {
                    recordLastUploadError(outboxRecord.driveId, outboxRecord.uniqueId, failure)
                    // Held and checked in under one lock, so a release can't land between: a sign-in that landed while
                    // this attempt ran makes it due now, not in five minutes.
                    val (retryAt, checkedIn) = lastErrorMutex.withLock {
                        // A row sent to another identity sits on that identity's drive: it waits for its app, not a drive of ours.
                        val waitsFor = e.causes().firstNotNullOfOrNull { (it as? AppNotSignedIn)?.clientId } ?: outboxRecord.driveId.toString()
                        signInHolds[outboxRecord.driveId to outboxRecord.uniqueId] = waitsFor
                        val releasedMeanwhile = (signInReleases[waitsFor] ?: 0) > (releasesBefore[waitsFor] ?: 0)
                        val at = if (releasedMeanwhile) UnixTimeUtc.now().milliseconds
                        else UnixTimeUtc.now().addSeconds(NO_DRIVE_KEY_RETRY_SECONDS).milliseconds
                        at to databaseManager.outbox.checkInUncharged(outboxRecord.checkOutStamp!!, at)
                    }
                    Logger.w(
                        "OutboxSync: no key for drive ${outboxRecord.driveId} or no sign-in for its app yet — uniqueId=${outboxRecord.uniqueId} " +
                            "checked back in uncharged, retry in ${(retryAt - UnixTimeUtc.now().milliseconds).coerceAtLeast(0) / 1000} s: ${failure.details}"
                    )
                    checkedInOrGone(outboxRecord, checkedIn)
                    emitFor(outboxRecord,BackendEvent.OutboxEvent.ItemFailed(outboxRecord.driveId, outboxRecord.uniqueId))
                    continue
                }

                val attempts = outboxRecord.checkOutCount + 1

                val permanentReason = classifyPermanentFailure(e)
                if (attempts >= MAX_RETRIES || permanentReason != null) {
                    val reason = if (permanentReason != null) {
                        "permanent failure ($permanentReason)"
                    } else {
                        "after $attempts failed attempts"
                    }
                    Logger.e(
                        "OutboxSync: DROPPING uniqueId=${outboxRecord.uniqueId} " +
                                "uploadType=${outboxRecord.uploadTypeLabel()} $reason. " +
                                "Last error: ${e.message}",
                        e
                    )
                    databaseManager.outbox.deleteByRowId(outboxRecord.rowId)
                    clearLastUploadError(outboxRecord.driveId, outboxRecord.uniqueId)

                    deleteEndedRowFiles(outboxRecord)

                    emitFor(outboxRecord,
                        BackendEvent.OutboxEvent.OutboxItemDropped(
                            outboxRecord.driveId,
                            outboxRecord.uniqueId,
                            attempts.toInt(),
                            reason = permanentReason ?: "retries exhausted ($attempts)",
                        )
                    )
                    continue
                }

                // Exponential backoff: 30s, 60s, 2m, 4m, 8m, 16m, 32m, 64m, 2h, 4h, 4h, ...
                val n = minOf(BASE_DELAY_SECONDS * (1L shl minOf(outboxRecord.checkOutCount.toInt(), 30)), MAX_DELAY_SECONDS)
                Logger.w(
                    "Failed upload for ${outboxRecord.uniqueId} uploadType=${outboxRecord.uploadTypeLabel()}, retry in $n seconds (attempt $attempts/$MAX_RETRIES)",
                    e
                )

                // nextRunTime is a MILLISECONDS epoch — checkout/nextScheduled
                // compare it against UnixTimeUtc.now().milliseconds. Storing
                // `.seconds` here (the pre-fix bug) made every backoff deadline
                // a ~1970s-era value, so failed rows were immediately
                // re-eligible and the 30s→4h backoff was never enforced.
                checkedInOrGone(
                    outboxRecord,
                    databaseManager.outbox.checkInFailed(outboxRecord.checkOutStamp!!, UnixTimeUtc.now().addSeconds(n).milliseconds),
                )
                // Remember why this attempt failed so Message Info can show the
                // reason instead of a bare "still sending" spinner.
                recordLastUploadError(outboxRecord.driveId, outboxRecord.uniqueId, failure)

                emitFor(outboxRecord,
                    BackendEvent.OutboxEvent.ItemFailed(
                        outboxRecord.driveId,
                        outboxRecord.uniqueId
                    )
                )

                emitFor(outboxRecord, BackendEvent.OutboxEvent.Failed(e.message ?: "Unknown error"))
            } finally {
                withContext(NonCancellable) {
                    checkoutMutex.withLock {
                        val key = outboxRecord.driveId to outboxRecord.uniqueId
                        if (runningUploads[key] === running) runningUploads.remove(key)
                    }
                }
                running.job.complete()
                running.released.complete(Unit)
                // No longer running on this worker — whether it completed, failed,
                // dropped, or the scope was cancelled. (On cancellation the row
                // stays checked out in the DB but is no longer in flight, so it
                // correctly reads as a zombie until clearCheckout revives it.)
                markCheckoutDone(outboxRecord.checkOutStamp)
                if (outboxRecord.priority >= OUTBOX_BULK_PRIORITY) bulkInFlight.decrementAndGet() else _nonBulkInFlight.update { it - 1 }
            }
        }
    }

    /**
     * Fire-and-forget send kick after a successful enqueue: the caller (e.g.
     * the chat Send button) must not wait on outbox worker startup. send() is
     * non-blocking today, but we launch it on the outbox's own scope so future
     * changes to send() can't leak back into the caller's suspension chain.
     */
    // Background rows (key header transforms) aren't anyone's upload: nothing on screen should hear of them.
    private suspend fun emitFor(row: Outbox, event: BackendEvent) {
        if (row.uploadType !in SILENT_UPLOAD_TYPES) eventBus.emit(event)
    }

    private fun kickIfEnqueued(result: EnqueueResult, sendNow: Boolean): EnqueueResult {
        if (sendNow && result.enqueued) {
            scope.launch { send() }
        }
        return result
    }

    public suspend fun tryEnqueue(
        request: DeleteFilesByGroupIdOutboxRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult = kickIfEnqueued(
        tryEnqueue(
            driveId = request.driveId,
            uniqueId = Uuid.random(),
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.DeleteFilesByGroupId,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    /** Under an id that others can wait for, as [groupDeletionKey]. */
    public suspend fun replaceEnqueue(
        request: DeleteFilesByGroupIdOutboxRequest,
        uniqueId: Uuid,
        dependencyUniqueId: Uuid?,
    ): EnqueueResult = kickIfEnqueued(
        replaceEnqueue(
            driveId = request.driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = dependencyUniqueId,
            priority = 100,
            uploadType = DriveOutboxUploader.DeleteFilesByGroupId,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow = true,
    )

    public suspend fun tryEnqueue(
        request: DeleteLocalFilesByFileIdRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult = kickIfEnqueued(
        tryEnqueue(
            driveId = request.driveId,
            uniqueId = Uuid.random(), //random because our request is a list of files
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.DeleteFile,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    public suspend fun tryEnqueue(
        request: UpdateFileByUniqueIdRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult = kickIfEnqueued(
        tryEnqueue(
            driveId = request.driveId,
            uniqueId = request.metadata.appData.uniqueId
                ?: error("unique id required to place in outbox"),
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.UpdateFile,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    public suspend fun replaceEnqueue(
        request: UpdateFileByUniqueIdRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true,
        uniqueId: Uuid = request.metadata.appData.uniqueId
            ?: error("unique id required to place in outbox"),
    ): EnqueueResult = kickIfEnqueued(
        replaceEnqueue(
            driveId = request.driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.UpdateFile,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    /** Replaces a pending change or delete of the same file: only the last one need reach its owner. */
    public suspend fun replaceEnqueue(request: UpdateFileOverPeerRequest): EnqueueResult = kickIfEnqueued(
        replaceEnqueue(
            driveId = request.driveId,
            uniqueId = request.uniqueId,
            dependencyUniqueId = null,
            priority = 100,
            uploadType = DriveOutboxUploader.UpdateFileOverPeer,
            json = OutboxSerializer.serialize(request),
        ),
        sendNow = true,
    )

    public suspend fun replaceEnqueue(request: DeleteFileOverPeerRequest): EnqueueResult = kickIfEnqueued(
        replaceEnqueue(
            driveId = request.driveId,
            uniqueId = request.uniqueId,
            dependencyUniqueId = null,
            priority = 100,
            uploadType = DriveOutboxUploader.DeleteFileOverPeer,
            json = OutboxSerializer.serialize(request),
        ),
        sendNow = true,
    )

    public suspend fun tryEnqueue(
        request: UploadFileRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true,
        overPeer: Boolean = false,
    ): EnqueueResult = kickIfEnqueued(
        tryEnqueue(
            driveId = request.driveId,
            uniqueId = request.metadata.appData.uniqueId
                ?: error("unique id required to place in outbox"),
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = if (overPeer) DriveOutboxUploader.UploadNewFileOverPeer else DriveOutboxUploader.UploadNewFile,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    /** Replace any pending row for this message with a fresh create. Used to
     *  coalesce an edit into a still-queued (not-yet-sent) create so the edit
     *  doesn't downgrade it to an UpdateFile and strand it. */
    public suspend fun replaceEnqueue(
        request: UploadFileRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult = kickIfEnqueued(
        replaceEnqueue(
            driveId = request.driveId,
            uniqueId = request.metadata.appData.uniqueId
                ?: error("unique id required to place in outbox"),
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.UploadNewFile,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    /**
     * Calls [onEnd] when an upload attempt at the row ends, however it ended, or when the drain goes idle without
     * having started it, once it's queued, while it isn't [isDueNow]. Call it before the enqueue: it listens from the call on.
     */
    public fun watchAttempt(driveId: Uuid, uniqueId: Uuid, onProgress: (Float) -> Unit, onEnd: () -> Unit): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val progress = launch(start = CoroutineStart.UNDISPATCHED) {
                    eventBus.progress.collect {
                        if (it is BackendEvent.OutboxEvent.ItemProgress && it.driveId == driveId && it.uniqueId == uniqueId) {
                            onProgress(it.progress / 100f)
                        }
                    }
                }
                // Only this attempt's events: the replayed one, and a replaced row's, came before it started.
                var queued = false
                var started = false
                eventBus.events.drop(eventBus.events.replayCache.size).first {
                    if (it is BackendEvent.OutboxEvent.Completed) return@first queued && !started && !isDueNow(driveId, uniqueId)
                    when {
                        it !is BackendEvent.OutboxEvent.RowEvent || it.driveId != driveId || it.uniqueId != uniqueId -> false
                        it is BackendEvent.OutboxEvent.ItemEnqueued -> { queued = true; false }
                        it is BackendEvent.OutboxEvent.ItemStarted -> { started = true; false }
                        else -> started
                    }
                }
                progress.cancel()
            } finally {
                onEnd()
            }
        }

    /** A row on [driveId] was queued, started or ended an attempt: a [pendingRowSnapshot] read before may be out of date. */
    public fun rowChanges(driveId: Uuid): Flow<BackendEvent.OutboxEvent.RowEvent> =
        eventBus.events.filterIsInstance<BackendEvent.OutboxEvent.RowEvent>().filter { it.driveId == driveId }

    /** Upload type of the pending row for (driveId, uniqueId), or null if none
     *  is queued. Lets a caller branch on create-vs-update before enqueuing. */
    public suspend fun pendingUploadType(driveId: Uuid, uniqueId: Uuid): Long? =
        databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId)?.uploadType

    /**
     * Durably enqueue a **scheduled push** (see [ScheduledPushOutboxUploader]). `replaceEnqueue`
     * gives last-writer-wins for a given (driveId, uniqueId): re-scheduling with a new `sendAt`
     * supersedes a still-queued schedule for the same key rather than colliding with it.
     */
    public suspend fun enqueueScheduledPush(
        driveId: Uuid,
        uniqueId: Uuid,
        request: SchedulePushNotificationRequest,
        priority: Long = 100,
        sendNow: Boolean = true,
    ): EnqueueResult = kickIfEnqueued(
        replaceEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = priority,
            uploadType = ScheduledPushOutboxUploader.SchedulePush,
            json = OutboxSerializer.serialize(request),
        ),
        sendNow,
    )

    /** Durably enqueue a **cancel** of a previously scheduled push. Replaces any pending push row
     *  for the same (driveId, uniqueId) — e.g. a still-queued schedule you're now retracting. */
    public suspend fun enqueueCancelScheduledPush(
        driveId: Uuid,
        uniqueId: Uuid,
        request: CancelScheduledPushRequest,
        priority: Long = 100,
        sendNow: Boolean = true,
    ): EnqueueResult = kickIfEnqueued(
        replaceEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = null,
            priority = priority,
            uploadType = ScheduledPushOutboxUploader.CancelPush,
            json = OutboxSerializer.serialize(request),
        ),
        sendNow,
    )

    /** The pending row deserialized as an [UploadFileRequest], or null when there
     *  is no pending row or it isn't an `UploadNewFile`. Lets an edit amend a
     *  still-queued create in place — preserving its media payloads — rather than
     *  replacing it with an update the server can't apply. */
    public suspend fun pendingUploadFileRequest(driveId: Uuid, uniqueId: Uuid): UploadFileRequest? {
        val row = databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId) ?: return null
        if (row.uploadType != DriveOutboxUploader.UploadNewFile) return null
        return OutboxSerializer.decode<UploadFileRequest>(row)
    }

    // In-memory last upload-failure reason per (driveId, uniqueId), surfaced as
    // the Message Info "why is it stuck" line. Deliberately NOT persisted: a
    // schema column would force a DATABASE_VERSION bump, and the upgrade path
    // wipes every table — including pending outbox rows (genuinely-unsent
    // messages). The reason is re-recorded on the next retry attempt, so the
    // only cost of keeping it in memory is a blank reason in the brief window
    // between a process restart and the next attempt. Guarded by its own mutex
    // (written on the drain worker, read from the UI).
    private val lastErrorMutex = Mutex()
    private val lastUploadErrorByRow = mutableMapOf<Pair<Uuid, Uuid>, UploadFailure>()
    // Released by an app's sign-in ([runSignInHolds]), else by their timer; in memory, so after a restart the timer.
    // Each held row, by the app or drive it waits for.
    private val signInHolds = mutableMapOf<Pair<Uuid, Uuid>, String>()
    private val signInReleases = mutableMapOf<String, Int>()

    private suspend fun recordLastUploadError(driveId: Uuid, uniqueId: Uuid, failure: UploadFailure) {
        lastErrorMutex.withLock {
            lastUploadErrorByRow[driveId to uniqueId] = failure
            // Whatever it waits for now isn't a sign-in; the sign-in path adds it back after this.
            signInHolds.remove(driveId to uniqueId)
        }
    }

    private suspend fun clearLastUploadError(driveId: Uuid, uniqueId: Uuid) {
        lastErrorMutex.withLock {
            lastUploadErrorByRow.remove(driveId to uniqueId)
            signInHolds.remove(driveId to uniqueId)
        }
    }

    private suspend fun lastUploadErrorFor(driveId: Uuid, uniqueId: Uuid): UploadFailure? =
        lastErrorMutex.withLock { lastUploadErrorByRow[driveId to uniqueId] }

    /**
     * [dependency], or if it is a row held for storage full, what that row waits on, and so on down the chain: the
     * first dependency that is not held. Held rows are known in memory only, so after a restart a row counts again
     * once its next attempt is refused.
     */
    private suspend fun skipStorageFullHolds(dependency: Uuid?): Uuid? {
        var current = dependency
        repeat(MAX_HELD_CHAIN) {
            val held = current ?: return null
            val isHeld = lastErrorMutex.withLock { lastUploadErrorByRow.any { (row, failure) -> row.second == held && failure.kind == FailureKind.StorageFull } }
            if (!isHeld) return held
            current = databaseManager.outbox.selectByUniqueId(held)?.dependencyUniqueId
        }
        return current
    }

    public companion object {
        private const val NO_DRIVE_KEY_RETRY_SECONDS = 300L

        /** Max outbox upload attempts before a row is dropped (~48h of backoff).
         *  Shown in Message Info as "Attempt N of MAX_ATTEMPTS". */
        public const val MAX_ATTEMPTS: Int = 20

        private val SILENT_UPLOAD_TYPES = setOf(DriveOutboxUploader.TransformKeyHeaders, DriveOutboxUploader.TagUntouchedFile)

        // When a 507 carries no Retry-After; the server sends an hour
        private const val STORAGE_FULL_RETRY_SECONDS = 3600L

        // Bounds the walk past held rows; a chain of held rows is at most the uploads queued while full
        private const val MAX_HELD_CHAIN = 100

        private const val LATEST_WRITE_ATTEMPTS = 3

        private const val LOCAL_APP_DATA_FOLLOW_UP_MASK = 0x4C4F43414C415050L

        internal fun localAppDataFollowUpKey(fileId: Uuid): Uuid = fileId.toLongs { msb, lsb ->
            Uuid.fromLongs(msb, lsb xor LOCAL_APP_DATA_FOLLOW_UP_MASK)
        }

        private const val GROUP_DELETION_MASK = 0x47524F555044454CL

        fun groupDeletionKey(groupId: Uuid): Uuid = groupId.toLongs { msb, lsb -> Uuid.fromLongs(msb, lsb xor GROUP_DELETION_MASK) }

        private const val TAG_UNTOUCHED_FILE_MASK = 0x544147554E544348L

        fun tagUntouchedFileKey(uniqueId: Uuid, tags: List<Uuid>): Uuid =
            tags.fold(uniqueId.toLongs { msb, lsb -> Uuid.fromLongs(msb, lsb xor TAG_UNTOUCHED_FILE_MASK) }) { key, tag ->
                key.toLongs { msb, lsb -> tag.toLongs { tagMsb, tagLsb -> Uuid.fromLongs(msb xor tagMsb, lsb xor tagLsb) } }
            }
    }

    // Checkout stamps of rows currently held by a LIVE upload worker in THIS
    // process. This is the exact "in-flight vs dead" signal — NO time-based
    // guessing (an upload can legitimately run for an hour): a checked-out DB row
    // whose stamp is NOT in here has no worker running it, so it's a zombie (the
    // worker died, or the process was killed — which empties this in-memory set,
    // so after a restart every still-checked-out row is correctly seen as dead).
    private val liveCheckoutMutex = Mutex()
    private val liveCheckoutStamps = mutableSetOf<Long>()

    private suspend fun markCheckoutLive(stamp: Long?) {
        stamp ?: return
        liveCheckoutMutex.withLock { liveCheckoutStamps.add(stamp) }
    }

    private suspend fun markCheckoutDone(stamp: Long?) {
        stamp ?: return
        liveCheckoutMutex.withLock { liveCheckoutStamps.remove(stamp) }
    }

    private suspend fun isCheckoutLive(stamp: Long?): Boolean {
        stamp ?: return false
        return liveCheckoutMutex.withLock { stamp in liveCheckoutStamps }
    }

    /** Display-oriented snapshot of the pending row for (driveId, uniqueId) —
     *  what Message Info needs to render "still sending, attempt N of M, next
     *  attempt in mm:ss / waiting on an earlier message / why it last failed"
     *  without deserializing the request json. */
    public data class PendingRowSnapshot(
        val uniqueId: Uuid,
        /** Milliseconds epoch of the next attempt (0 / sentinel = "shortly").
         *  Rows written before the checkInFailed unit fix may carry a
         *  seconds-epoch value — display code must normalize. */
        val nextRunTime: Long,
        val checkOutCount: Long,
        /** True when the row is checked out in the DB. NOTE: this alone does not
         *  mean it's uploading — a zombie (dead worker) is also checked out. Use
         *  [isActivelyUploading] to tell them apart. */
        val isCheckedOut: Boolean,
        val uploadType: Long,
        /** True when a LIVE upload worker is genuinely running this checkout right
         *  now (its stamp is held in [liveCheckoutStamps]). Exact, with no
         *  time-based guess — an upload may legitimately run for an hour.
         *  `isCheckedOut && !isActivelyUploading` ⇒ a zombie: the UI shows
         *  "stuck" and offers Try now. */
        val isActivelyUploading: Boolean = false,
        /** The message this row is queued behind, if any. */
        val dependencyUniqueId: Uuid? = null,
        /** True when [dependencyUniqueId] still has a row in the outbox — i.e.
         *  this message is blocked waiting for that earlier one to send. */
        val dependencyPending: Boolean = false,
        /** Why the last upload attempt failed, or null when no attempt has
         *  failed yet this session. */
        val lastError: UploadFailure? = null,
    ) {
        /** [lastError] under the id the log has it by. */
        val errorReport: String? get() = lastError?.let { "$uniqueId\n${it.details}" }
    }

    /** Whether the row is queued and free to upload now: in flight, or due and not waiting on an earlier row. */
    public suspend fun isDueNow(driveId: Uuid, uniqueId: Uuid): Boolean {
        val row = databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId) ?: return false
        if (row.checkOutStamp != null) return true
        return row.nextRunTime <= UnixTimeUtc.now().milliseconds &&
            row.dependencyUniqueId?.let { databaseManager.outbox.existsByUniqueId(it) } != true
    }

    public suspend fun pendingRowSnapshot(driveId: Uuid, uniqueId: Uuid): PendingRowSnapshot? {
        val row = databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId) ?: return null
        return row.toSnapshot()
    }

    private suspend fun Outbox.toSnapshot(): PendingRowSnapshot {
        val dependencyPending = dependencyUniqueId?.let { databaseManager.outbox.existsByUniqueId(it) } ?: false
        return PendingRowSnapshot(
            uniqueId = uniqueId,
            nextRunTime = nextRunTime,
            checkOutCount = checkOutCount,
            isCheckedOut = checkOutStamp != null,
            uploadType = uploadType,
            isActivelyUploading = isCheckoutLive(checkOutStamp),
            dependencyUniqueId = dependencyUniqueId,
            dependencyPending = dependencyPending,
            lastError = lastUploadErrorFor(driveId, uniqueId),
        )
    }

    /**
     * Snapshot of the row at the head of [uniqueId]'s dependency chain — the
     * earlier message it's actually blocked on. Walks `dependencyUniqueId`
     * pointers (which still have a row) to the deepest pending ancestor and
     * returns its snapshot, so Message Info can report the blocker's real state
     * (checked-out/stuck, attempt #, next-attempt countdown, last error) instead
     * of a bare "waiting". Returns null when nothing is blocking. Bounded by a
     * visited-set + depth cap against a malformed cycle.
     */
    public suspend fun blockingRowSnapshot(driveId: Uuid, uniqueId: Uuid): PendingRowSnapshot? {
        val visited = mutableSetOf(uniqueId)
        var dep = databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId)?.dependencyUniqueId
        var head: Outbox? = null
        var guard = 0
        while (dep != null && visited.add(dep) && guard++ < MAX_ATTEMPTS) {
            val depRow = databaseManager.outbox.selectByUniqueId(dep) ?: break
            head = depRow
            dep = depRow.dependencyUniqueId
        }
        return head?.toSnapshot()
    }

    /** Whether the file's pending row is a create no worker has tried or holds: none of it can have reached the server yet. */
    public suspend fun isUntriedCreate(driveId: Uuid, uniqueId: Uuid): Boolean =
        databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId)
            // A retry sets nextRunTime even when the failure isn't counted, as a lost connection's isn't.
            ?.let { it.uploadType.isCreate() && it.checkOutStamp == null && it.checkOutCount == 0L && it.nextRunTime == 0L } == true

    /**
     * Cancel the pending outbox row for (driveId, uniqueId), if any — but never
     * a row whose upload is in flight: deleting a checked-out row doesn't stop
     * the worker (it already read the row), it only turns the cancel into a
     * silent lie while the request still ships. Callers branch on the returned
     * [CancelOutcome] instead of guessing.
     */
    public suspend fun cancelPending(driveId: Uuid, uniqueId: Uuid): CancelOutcome = withContext(NonCancellable) {
        val seen = databaseManager.outbox.removeIdle(driveId, uniqueId) ?: return@withContext CancelOutcome.NothingPending
        val isCreate = seen.row.uploadType.isCreate()
        if (!seen.deleted) return@withContext CancelOutcome.InFlight(isCreate)
        Logger.i("OutboxSync: cancelPending removed queued ${if (isCreate) "create" else "row"} uniqueId=$uniqueId")
        clearLastUploadError(driveId, uniqueId)
        // Before returning, so a caller that queues again under this key can't race the cleanup.
        withContext(ioDispatcher) { deleteEndedRowFiles(seen.row) }
        if (isCreate) CancelOutcome.CancelledCreate else CancelOutcome.Cancelled
    }

    /**
     * [cancelPending] that first stops a create running on a worker in this process and waits for the worker to let
     * go of the row. The server may have taken the whole request before the stop: the caller must still delete the
     * file there by its uniqueId. [CancelOutcome.Stopped] only when this call stopped it; a create that finished first
     * gives what [cancelPending] gives. A running edit isn't stopped. InFlight(isCreate = true) only when no worker
     * here holds the create (a zombie).
     */
    public suspend fun stopUpload(driveId: Uuid, uniqueId: Uuid): CancelOutcome =
        withContext(NonCancellable) { stopRunningUpload(driveId, uniqueId) }

    private suspend fun stopRunningUpload(driveId: Uuid, uniqueId: Uuid): CancelOutcome {
        while (true) {
            var stopsIt = false
            // Under the lock, so no worker checks the row out between the look and the cancel.
            val running = checkoutMutex.withLock {
                runningUploads[driveId to uniqueId]?.takeIf { it.isCreate }
                    ?.also { stopsIt = !it.stopRequested; it.stopRequested = true }
                    ?: return cancelPending(driveId, uniqueId)
            }
            if (stopsIt) {
                Logger.i("OutboxSync: stopping upload uniqueId=$uniqueId")
                running.job.cancel()
            }
            running.released.await()
            if (stopsIt && running.stopped) return CancelOutcome.Stopped
        }
    }

    /** The rows on [driveId] held for want of a sign-in, now; a row backing off for another reason keeps its wait. */
    suspend fun runSignInHolds(driveId: Uuid) = runSignInHolds(driveId.toString())

    /** The rows held for want of [clientId]'s sign-in, now, whatever drive they sit on. */
    suspend fun runAppSignInHolds(clientId: String) = runSignInHolds(clientId)

    private suspend fun runSignInHolds(waitsFor: String) {
        val now = UnixTimeUtc.now().milliseconds
        val held = lastErrorMutex.withLock {
            signInReleases[waitsFor] = (signInReleases[waitsFor] ?: 0) + 1
            signInHolds.filterValues { it == waitsFor }.keys.toList().onEach(signInHolds::remove)
        }
        if (held.count { (drive, unique) -> databaseManager.outbox.setNextRunTime(drive, unique, now) > 0 } > 0) send()
    }

    /**
     * Force a queued (backed-off) row to be eligible immediately and kick the
     * send loop — the "Try now" button. Returns false when nothing changed:
     * the row is gone (already sent/dropped) or currently checked out (the
     * upload is literally running — a harmless no-op either way). A row with
     * an unresolved dependency gets its time reset but still waits for the
     * dependency to drain (the checkout SQL's NOT EXISTS guard).
     */
    public suspend fun runNow(driveId: Uuid, uniqueId: Uuid): Boolean {
        val changed = databaseManager.outbox.setNextRunTime(driveId, uniqueId, 0L)
        if (changed > 0) {
            scope.launch { send() }
        }
        return changed > 0
    }

    /**
     * "Try now" that also resolves the blocker(s): the row for (driveId,
     * uniqueId) may be waiting on an earlier message that is either backed off
     * or whose own row is a checked-out zombie (its worker died — a checked-out
     * row strands its dependents via the gate and can't be reset by
     * setNextRunTime). This:
     *  1. runs [clearCheckout] — the existing, idle-gated reconnect cleanup
     *     (waits until no worker is active, then checks zombies back in) — so a
     *     dead blocker can run again, using the same safe mechanism the WS
     *     reconnect does rather than an age-bounded background reclaim;
     *  2. resets this row and every still-pending ancestor in its dependency
     *     chain to run immediately, and kicks the send loop.
     * The chain then drains in dependency order: the head runs (recover-as-Sent
     * / drop) → its row clears → the gate opens → dependents flow. Resolves a
     * stuck "waiting on an earlier message" without deleting anything. Returns
     * true when at least one row was reset.
     */
    public suspend fun runNowResolvingDependencies(driveId: Uuid, uniqueId: Uuid): Boolean {
        // Reuse the reconnect-style cleanup (idle-gated, safe — never clears a
        // row while a worker holds it) to revive a checked-out zombie blocker.
        clearCheckout()
        var changed = 0L
        val visited = mutableSetOf<Uuid>()
        var row = databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId)
        var guard = 0
        while (row != null && visited.add(row.uniqueId) && guard++ <= MAX_ATTEMPTS) {
            changed += databaseManager.outbox.setNextRunTime(row.driveId, row.uniqueId, 0L)
            val dep = row.dependencyUniqueId ?: break
            row = databaseManager.outbox.selectByUniqueId(dep)
        }
        Logger.i("OutboxSync: runNowResolvingDependencies reset $changed row(s) in the chain for uniqueId=$uniqueId")
        scope.launch { send() }
        return changed > 0L
    }

    public suspend fun tryEnqueue(
        request: UpdateLocalMetadataTagsOutboxRequest,
        driveId: Uuid,
        uniqueId: Uuid,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult = kickIfEnqueued(
        tryEnqueue(
            driveId = driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.UpdateLocalMetadataTags,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    public suspend fun tryEnqueue(
        request: UpdateLocalAppdataContentOutboxRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult {
        Logger.d(tag = "MarkAsRead") {
            "OutboxSync.tryEnqueue(UpdateLocalAppdataContent): drive=${request.driveId} fileId=${request.fileId} hasIv=${request.iv != null} sendNow=$sendNow"
        }
        val result = tryEnqueue(
            driveId = request.driveId,
            uniqueId = request.fileId,
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.UpdateLocalMetadataContent,
            json = OutboxSerializer.serialize(request)
        )
        Logger.d(tag = "MarkAsRead") {
            "OutboxSync.tryEnqueue(UpdateLocalAppdataContent): result=$result drive=${request.driveId} fileId=${request.fileId}"
        }
        return kickIfEnqueued(result, sendNow)
    }

    /**
     * Queue a whole-content localAppData write so the newest snapshot always goes out last.
     * `tryEnqueue` would drop it as `AlreadyQueued` behind an older pending row, and that row
     * sends its stale snapshot. Two slots per file: a pending row is replaced in place, an
     * in-flight row is never touched, and the newer write waits in the other slot behind it.
     */
    public suspend fun enqueueLatest(
        request: UpdateLocalAppdataContentOutboxRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult {
        val json = OutboxSerializer.serialize(request)
        val keyA = request.fileId
        val keyB = localAppDataFollowUpKey(keyA)
        val result = latestWriteMutex.withLock {
            var outcome: EnqueueResult = EnqueueResult.AlreadyQueued
            repeat(LATEST_WRITE_ATTEMPTS) {
                val a = databaseManager.outbox.selectByDriveAndUnique(request.driveId, keyA)
                val b = databaseManager.outbox.selectByDriveAndUnique(request.driveId, keyB)
                val target = when {
                    a == null && b == null -> keyA
                    a == null -> if (b!!.checkOutStamp == null) keyB else keyA
                    b == null -> if (a.checkOutStamp == null) keyA else keyB
                    a.checkOutStamp != null && b.checkOutStamp != null -> {
                        Logger.w("OutboxSync: enqueueLatest found both slots in flight ($keyA, $keyB) — dropping the newer write")
                        return@withLock EnqueueResult.AlreadyQueued
                    }
                    a.checkOutStamp != null -> keyB
                    b.checkOutStamp != null -> keyA
                    // Both pending: the one waiting on the other holds the newest snapshot.
                    a.dependencyUniqueId == keyB -> keyA
                    else -> keyB
                }
                val targetRow = if (target == keyA) a else b
                val otherKey = if (target == keyA) keyB else keyA
                val otherRow = if (target == keyA) b else a
                if (targetRow != null &&
                    databaseManager.outbox.deleteByIfNotCheckedOut(request.driveId, target) == 0L
                ) {
                    return@repeat // a worker checked it out meanwhile; re-evaluate
                }
                outcome = tryEnqueue(
                    driveId = request.driveId,
                    uniqueId = target,
                    dependencyUniqueId = if (otherRow != null) otherKey else dependencyUniqueId ?: targetRow?.dependencyUniqueId,
                    priority = priority,
                    uploadType = DriveOutboxUploader.UpdateLocalMetadataContent,
                    json = json,
                )
                return@withLock outcome
            }
            outcome
        }
        return kickIfEnqueued(result, sendNow)
    }

    /**
     * Waits on the file's own row, or on [after], a row that must go first; one per file and tags, so queued again
     * it's AlreadyQueued.
     */
    public suspend fun tryEnqueue(request: TagUntouchedFileOutboxRequest, priority: Long, sendNow: Boolean, after: Uuid? = null): EnqueueResult = kickIfEnqueued(
        tryEnqueue(
            driveId = request.driveId,
            uniqueId = tagUntouchedFileKey(request.uniqueId, request.tags),
            dependencyUniqueId = after ?: request.uniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.TagUntouchedFile,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    public suspend fun tryEnqueue(
        request: ToggleReactionOutboxRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult = kickIfEnqueued(
        tryEnqueue(
            driveId = request.driveId,
            uniqueId = Uuid.random(),
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.ToggleReaction,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    /**
     * One row per [uniqueId] (a per-scope key derived by the caller): a newer set-state for
     * the same scope supersedes a pending one instead of queueing behind it, so rapid taps
     * converge on the last state and a backed-off stale row can never replay over a fresh one.
     */
    public suspend fun replaceEnqueue(
        request: SetReactionsOutboxRequest,
        uniqueId: Uuid,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult = kickIfEnqueued(
        replaceEnqueue(
            driveId = request.driveId,
            uniqueId = uniqueId,
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.SetReactions,
            json = OutboxSerializer.serialize(request)
        ),
        sendNow,
    )

    public suspend fun tryEnqueue(
        request: SendReadReceiptByFileIdsOutboxRequest,
        priority: Long = 100,
        dependencyUniqueId: Uuid? = null,
        sendNow: Boolean = true
    ): EnqueueResult {
        Logger.d(tag = "MarkAsRead") {
            "OutboxSync.tryEnqueue(SendReadReceiptByFileIds): drive=${request.driveId} fileIdsCount=${request.fileIds.size} sendNow=$sendNow"
        }
        val result = tryEnqueue(
            driveId = request.driveId,
            uniqueId = Uuid.random(),
            dependencyUniqueId = dependencyUniqueId,
            priority = priority,
            uploadType = DriveOutboxUploader.SendReadReceiptByFileIds,
            json = OutboxSerializer.serialize(request)
        )
        Logger.d(tag = "MarkAsRead") {
            "OutboxSync.tryEnqueue(SendReadReceiptByFileIds): result=$result drive=${request.driveId}"
        }
        return kickIfEnqueued(result, sendNow)
    }

    /** Like tryEnqueue but replaces any existing pending item with the same (driveId, uniqueId).
     *  Use when the new request supersedes a stale pending one, e.g. a conversation file update
     *  that was queued while offline and is now outdated. The replaced row's payload files are deleted,
     *  except those the new request lists under the same path. */
    public suspend fun replaceEnqueue(
        driveId: Uuid,
        uniqueId: Uuid,
        dependencyUniqueId: Uuid? = null,
        priority: Long,
        uploadType: Long,
        json: String
    ): EnqueueResult {
        // Defense in depth: never silently downgrade a pending create to an
        // update. Chat's edit path coalesces into a create before reaching here
        // (see ChatMessageSenderService.updateMessage); this guard ensures no
        // current or future caller can strand a not-yet-sent message instead.
        val existing = databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId)
        // Only the last change need reach the owner, but a change after a delete would undo it.
        if (uploadType == DriveOutboxUploader.UpdateFileOverPeer && existing?.uploadType == DriveOutboxUploader.DeleteFileOverPeer) {
            return EnqueueResult.AlreadyQueued
        }
        if (wouldStrandPendingCreate(existing?.uploadType, uploadType)) {
            Logger.w(
                "OutboxSync: refusing to replace a pending UploadNewFile with an UpdateFile " +
                    "for uniqueId=$uniqueId — would strand the un-sent create."
            )
            return EnqueueResult.WouldStrandCreate
        }
        if (existing != null) {
            Logger.i(
                "OutboxSync: replaceEnqueue superseding pending uniqueId=$uniqueId " +
                    "${existing.uploadTypeLabel()} attempts=${existing.checkOutCount} " +
                    "inFlight=${existing.checkOutStamp != null} with ${uploadTypeName(uploadType)}"
            )
        }
        // Not cancellable between the delete and the insert, or the pending row is lost.
        return withContext(NonCancellable) {
            // Only an idle row is deleted here with its files; one a worker checked out (perhaps since the read
            // above) is removed without them, and its upload deletes them when it ends.
            val replaced = databaseManager.outbox.removeIdle(driveId, uniqueId)?.takeIf { it.deleted }?.row
            if (replaced == null && existing != null) databaseManager.outbox.deleteBy(driveId, uniqueId)
            val result = tryEnqueue(driveId, uniqueId, dependencyUniqueId, priority, uploadType, json)
            if (replaced != null) scope.launch { deleteEndedRowFiles(replaced) }
            result
        }
    }

    public suspend fun tryEnqueue(
        driveId: Uuid,
        uniqueId: Uuid,
        dependencyUniqueId: Uuid? = null,
        priority: Long,
        uploadType: Long,
        json: String
    ): EnqueueResult {
        try {
            // A new file queued behind one held for storage full waits on what that one waits on instead; so does a
            // deletion, which makes room
            val dependency = if (uploadType == DriveOutboxUploader.UploadNewFile || uploadType == DriveOutboxUploader.DeleteFilesByGroupId) {
                skipStorageFullHolds(dependencyUniqueId)
            } else {
                dependencyUniqueId
            }
            databaseManager.outbox.insert(
                driveId,
                uniqueId,
                dependencyUniqueId = dependency,
                priority = priority,
                uploadType = uploadType,
                json = json.toUtf8ByteArray(),
                filePaths = null
            )

            if (uploadType !in SILENT_UPLOAD_TYPES) eventBus.emit(BackendEvent.OutboxEvent.ItemEnqueued(driveId, uniqueId))

            return EnqueueResult.Enqueued

        } catch (e: CancellationException) {
            // The caller's coroutine was cancelled — propagate; classifying it
            // as Failed would misreport routine cancellation as a lost request.
            throw e
        } catch (t: Throwable) {
            // Tell the benign UNIQUE(driveId, uniqueId) collision apart from a
            // real DB failure: if a pending row exists for this key, the insert
            // hit the constraint. (Driver-agnostic — constraint exception types
            // differ across JDBC/Android/native.)
            val alreadyQueued = runCatching {
                databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId) != null
            }.getOrDefault(false)
            if (alreadyQueued) {
                Logger.i("OutboxSync: tryEnqueue found a pending row for uniqueId=$uniqueId — AlreadyQueued")
                return EnqueueResult.AlreadyQueued
            }
            Logger.e("OutboxSync - Failed to Enqueue", t)
            return EnqueueResult.Failed(t)
        }
    }

    /**
     * A row that ended (sent, dropped, replaced, cancelled, or checked in after it was replaced) no longer needs its payload files.
     * They're deleted with their `hls_<uuid>/` directories, except a file the row now queued under the same key lists, or
     * anything in an `hls_<uuid>/` directory that row uses: an edit coalesced into a pending send reuses its media.
     * Never fails the caller: a failure is logged.
     */
    private suspend fun deleteEndedRowFiles(row: Outbox) {
        try {
            val payloads = payloadsOf(row.uploadType, row.json.decodeToString())
            if (payloads.isNullOrEmpty()) return
            val current = databaseManager.outbox.selectByDriveAndUnique(row.driveId, row.uniqueId)
            val kept = current?.let { payloadsOf(it.uploadType, it.json.decodeToString()) }.orEmpty()
            val keptFiles = kept.mapTo(HashSet()) { it.filePath }
            val keptHlsDirs = kept.mapNotNullTo(HashSet()) { hlsScratchDir(it.filePath) }
            val gone = payloads.filter { it.filePath !in keptFiles && hlsScratchDir(it.filePath) !in keptHlsDirs }
            for (p in gone) {
                val path = p.filePath
                if (path.startsWith("content:")) continue // Android share-in and picker URIs aren't ours to touch
                runCatching {
                    val okio = path.toPath()
                    if (fileSystem.exists(okio)) fileSystem.delete(okio)
                }.onFailure {
                    Logger.w("OutboxSync: payload file delete failed for $path", it)
                }
            }
            cleanupHlsScratch(gone, fileSystem)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("OutboxSync: payload cleanup failed for uniqueId=${row.uniqueId}", e)
        }
    }

    /** A check-in that matched no row means the row was replaced while it uploaded: nobody else ends it. */
    private suspend fun checkedInOrGone(row: Outbox, rowsCheckedIn: Long) {
        if (rowsCheckedIn == 0L) deleteEndedRowFiles(row)
    }

    private fun payloadsOf(uploadType: Long, json: String): List<PayloadFile>? = when (uploadType) {
        // Lenient on purpose: cleanup must still read a stale row's request.
        DriveOutboxUploader.UploadNewFile, DriveOutboxUploader.UploadNewFileOverPeer ->
            OdinSystemSerializer.deserialize<UploadFileRequest>(json).payloads
        DriveOutboxUploader.UpdateFile ->
            OdinSystemSerializer.deserialize<UpdateFileByUniqueIdRequest>(json).payloads
        else -> null
    }

    /**
     * Fire-and-forget self-heal for the durable encrypted-payload temp dir (`outbox-temp/`, #844).
     * Runs [reapIdleOutboxTemps] on the outbox scope. Wire it from a post-auth hook.
     */
    fun scheduleIdleOutboxTempReap(outboxTempDir: String) {
        scope.launch { runCatching { reapIdleOutboxTemps(outboxTempDir) } }
    }

    /**
     * Reap crash-orphaned encrypted payload temps from `outbox-temp/`. The dir is KEEP-protected
     * from the CacheSweeper (a pending send's payload must survive), so this is its self-heal.
     *
     * Two conditions make it provably safe to delete, so we never touch a live payload:
     *  1. **Outbox idle** (`count() == 0`) — nothing pending or in-flight references any file here,
     *     so every file is an orphan. A completed row deletes its own temp; a still-pending one
     *     (incl. an offline send waiting indefinitely) keeps `count() > 0` and skips this entirely.
     *  2. **Older than [maxAgeMs]** — closes the only race: an enc temp written for a brand-new send
     *     microseconds before its row is inserted is seconds old, so the age floor never reaps it.
     *     This is what makes the reap safe to run at ANY time, not just at startup.
     *
     * Fail-safe: a file whose mtime can't be read is skipped, never deleted.
     */
    suspend fun reapIdleOutboxTemps(
        outboxTempDir: String,
        maxAgeMs: Long = 24 * 60 * 60 * 1000L,
        nowMs: Long = UnixTimeUtc.now().milliseconds,
    ) {
        if (databaseManager.outbox.count() > 0L) return
        val dir = outboxTempDir.toPath()
        if (!fileSystem.exists(dir)) return
        val cutoff = nowMs - maxAgeMs
        val files = runCatching { fileSystem.list(dir) }.getOrNull() ?: return
        var reaped = 0
        for (f in files) {
            val meta = fileSystem.metadataOrNull(f) ?: continue
            val mtime = meta.lastModifiedAtMillis ?: continue
            if (mtime >= cutoff) continue
            if (meta.isDirectory) {
                // Staged HLS payloads are whole hls_<uuid>/ directories (#842) — a flat
                // delete() fails on a non-empty dir, so they'd leak forever. Recursive-
                // delete them (age-gated on the dir's own mtime, same idle precondition).
                // Any OTHER directory shape is unexpected here: skip it, never guess.
                if (f.name.startsWith(AppCacheDirs.HLS_DIR_PREFIX) &&
                    safeDeleteRecursively(outboxTempDir, f.name, fileSystem)
                ) reaped++
            } else {
                runCatching { fileSystem.delete(f) }.onSuccess { reaped++ }
            }
        }
        if (reaped > 0) Logger.i("OutboxSync: reaped $reaped orphaned outbox-temp entrie(s) (outbox idle, >${maxAgeMs}ms old)")
    }

    suspend fun clearCheckout(timeoutMs: Long = 10_000) {
        val start = UnixTimeUtc.now().milliseconds
        // Instrumentation: this is the only path that revives zombie checked-out
        // rows (it runs from AuthConnectionCoordinator.onConnected). If a row
        // stays stranded across restarts, the log here tells us which leg failed:
        // never called (onConnected never fired), timed out (a worker is wedged),
        // or ran and cleared N rows.
        val outstanding = activeThreads.value
        Logger.i("OutboxSync: clearCheckout() ENTER — activeWorkers=$outstanding (waiting for idle, timeout=${timeoutMs}ms)")

        while (activeThreads.value > 0) {
            if (UnixTimeUtc.now().milliseconds - start > timeoutMs) {
                Logger.w(
                    "OutboxSync: clearCheckout() TIMED OUT after ${timeoutMs}ms with " +
                        "${activeThreads.value} worker(s) still active — checked-out rows NOT cleared; " +
                        "any zombie stays stranded until the next idle reconnect"
                )
                return
            }
            delay(50)
        }

        val cleared = checkoutMutex.withLock {
            databaseManager.outbox.clearCheckedOut()
        }
        Logger.i("OutboxSync: clearCheckout() DONE — checked $cleared row(s) back in (waited ${UnixTimeUtc.now().milliseconds - start}ms)")
    }
}


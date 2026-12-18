package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.image.MediaQuality
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.video.BackgroundVideoWork
import id.homebase.api.video.VideoCompressionService
import id.homebase.api.video.VideoWorkYieldedException
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.upload.UploadService
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/** A file of an imported folder, and where it goes once it's in Photos. */
data class ImportFile(val file: DroppedFile, val donePath: String)

/** An imported folder's files, listed as a dropped folder's are; [done] is the folder they move into. */
data class ImportListing(val done: String, val files: List<ImportFile>, val unreadable: Int = 0)

/**
 * Folders on disk that can be imported. [doneFolderOf] is `<folder> (in Homebase)` beside the folder, or `Completed
 * import` inside a drive's root, never translated; [list] leaves it out, and gives each file its path under it, the
 * same as under the folder (PHOTOS_SYNC.md section 3.7).
 */
interface ImportFolders {
    fun pathOf(folder: PlatformFile): String

    fun doneFolderOf(root: String): String

    /** The service's name when [root] is the top folder a sync service keeps in the cloud, such as OneDrive's. */
    fun syncServiceOf(root: String): String?

    /** Null when [root] isn't there now: a drive that's unplugged, or a cloud folder not yet mounted. */
    suspend fun list(root: String): ImportListing?
}

/** Null where no folder on disk can be picked to import: Android, iOS and the web. */
expect fun importFolders(): ImportFolders?

/** The one import not yet finished, with the video quality read when it started. */
@Serializable
data class UnfinishedImport(val root: String, val videoQuality: MediaQuality)

interface FolderImportStore {
    suspend fun read(): UnfinishedImport?

    suspend fun write(import: UnfinishedImport?)
}

/** Per identity: lives in KeyValue, which logout wipes. */
class KeyValueFolderImportStore(private val databaseManager: DatabaseManager) : FolderImportStore {
    override suspend fun read(): UnfinishedImport? =
        databaseManager.keyValue.selectByKey(KEY)?.data_?.let { OdinSystemSerializer.deserialize(it.decodeToString()) }

    override suspend fun write(import: UnfinishedImport?) {
        if (import == null) {
            databaseManager.keyValue.deleteByKey(KEY)
        } else {
            databaseManager.keyValue.upsertValue(KEY, OdinSystemSerializer.serialize(import).encodeToByteArray())
        }
    }

    private companion object {
        val KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0a03")
    }
}

sealed interface ImportCheck {
    data class Ready(val done: String) : ImportCheck

    /** Moving files out of a sync service's top folder deletes them from its cloud. */
    data class SyncServiceFolder(val service: String) : ImportCheck

    /** One import at a time: [root]'s isn't finished. */
    data class AnotherUnfinished(val root: String) : ImportCheck
}

sealed interface FolderImportOutcome {
    data class Blocked(val reason: BackupPauseReason) : FolderImportOutcome

    /** Kept, to carry on once the folder is back. */
    data class FolderMissing(val root: String) : FolderImportOutcome

    /** The folder couldn't be listed, in [reason]'s words. */
    data class Failed(val reason: String) : FolderImportOutcome

    data class Ran(
        val done: String,
        val moved: Int,
        /** Still with the Outbox: they move once it sends them, and the import carries on until they have. */
        val uploading: Int,
        val notMedia: Int,
        val failed: Int,
        val failure: PhotoDropFailure?,
    ) : FolderImportOutcome {
        val finished: Boolean get() = uploading == 0
    }
}

/** One video prepared at a time, and photos' clips one at a time beside it, as the backup's are. */
internal class TranscodeTurns {
    private val video = Mutex()
    private val clips = Mutex()

    suspend fun <T> video(handOff: suspend () -> T): T = video.withLock { handOff() }

    /** Gives way to a video before the photo's upload is built; once it has, [gaveWay] waits its turn instead. */
    fun clip(gaveWay: Boolean) = object : TranscodeGuard {
        override fun giveWayIfBusy() {
            if (!gaveWay && video.isLocked) throw VideoWorkYieldedException()
        }

        override suspend fun invoke(transcode: suspend () -> HandOffResult): HandOffResult? {
            giveWayIfBusy()
            if (gaveWay) video.lock()
            try {
                // Bounded, as the backup's: behind a clip that hangs, the photo goes without its clip, which the original keeps.
                withTimeoutOrNull(CLIP_WAIT) { clips.lock() } ?: return null.also {
                    Logger.w(tag = TAG) { "a clip waited a minute behind another; sending the photo without it" }
                }
                try {
                    return transcode()
                } finally {
                    clips.unlock()
                }
            } finally {
                if (gaveWay) video.unlock()
            }
        }
    }

    suspend fun awaitVideo() = video.withLock { }

    private companion object {
        const val TAG = "FolderImport"
        val CLIP_WAIT = 1.minutes
    }
}

/**
 * One large folder moved into Photos: each file is sent as a drop's is, then moved out of the folder into
 * [ImportFolders.doneFolderOf] once it's there, so what's left in the folder is what's left to do. One import at a time.
 */
class FolderImport(
    private val folders: ImportFolders?,
    private val store: FolderImportStore,
    private val fileOps: FileOperationsProvider,
    private val settings: () -> BackupSettings,
    private val dedupe: BackupDedupe,
    private val drive: BackupDrive,
    private val isStorageFull: suspend () -> Boolean,
    private val outboxSync: OutboxSync,
    private val uploadService: UploadService,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
) {
    val isSupported: Boolean get() = folders != null

    private val _progress = MutableStateFlow<PhotoDropProgress?>(null)
    val progress: StateFlow<PhotoDropProgress?> = _progress.asStateFlow()

    private val _outcome = MutableStateFlow<FolderImportOutcome?>(null)
    val outcome: StateFlow<FolderImportOutcome?> = _outcome.asStateFlow()

    fun outcomeShown(shown: FolderImportOutcome) {
        _outcome.compareAndSet(shown, null)
    }

    // Outlives a run: a file the Outbox is still retrying moves whenever it's sent.
    private val waitingToMove = MutableStateFlow<Map<Uuid, List<ImportFile>>>(emptyMap())
    private val verdicts = MutableSharedFlow<Verdict>(extraBufferCapacity = Channel.UNLIMITED)
    private var running: Job? = null
    @Volatile
    private var resumed = false

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            eventBus.events.collect { event ->
                val verdict = when (event) {
                    is BackendEvent.OutboxEvent.ItemCompleted -> if (event.driveId == PhotobaseProtocol.DriveAlias) {
                        val files = take(event.uniqueId) ?: return@collect
                        val moved = files.map { move(it) }
                        Verdict.Sent(event.uniqueId, moved.count { it == null }, moved.filterNotNull())
                    } else {
                        return@collect
                    }
                    is BackendEvent.OutboxEvent.OutboxItemDropped -> if (event.driveId == PhotobaseProtocol.DriveAlias) {
                        val files = take(event.uniqueId) ?: return@collect
                        Logger.w(tag = TAG) { "Outbox dropped ${event.uniqueId}: ${event.reason}" }
                        Verdict.Dropped(event.uniqueId, files.size, PhotoDropFailure.Said(event.reason))
                    } else {
                        return@collect
                    }
                    is BackendEvent.OutboxEvent.ItemFailed -> if (event.driveId == PhotobaseProtocol.DriveAlias) {
                        Verdict.Retrying(event.uniqueId)
                    } else {
                        return@collect
                    }
                    else -> return@collect
                }
                verdicts.emit(verdict)
            }
        }
    }

    /** Whether [folder] can be imported now; picking the unfinished import's own folder carries it on. */
    suspend fun check(folder: PlatformFile): ImportCheck? {
        val folders = folders ?: return null
        val root = folders.pathOf(folder)
        folders.syncServiceOf(root)?.let { return ImportCheck.SyncServiceFolder(it) }
        val unfinished = try {
            store.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "couldn't read the unfinished import" }
            null
        }
        unfinished?.root?.takeIf { it != root }?.let { return ImportCheck.AnotherUnfinished(it) }
        return ImportCheck.Ready(folders.doneFolderOf(root))
    }

    /** Remembered before it runs, so a stop carries on with [resume]. Does nothing while an import is going. */
    fun start(folder: PlatformFile) {
        val folders = folders ?: return
        if (!_progress.compareAndSet(null, PhotoDropProgress())) return
        val import = UnfinishedImport(folders.pathOf(folder), settings().videoQuality)
        running = scope.launch { _outcome.value = runReporting(import) { store.write(import) } }
    }

    /** Before sign-out: what's running and waiting belongs to the identity leaving; its stored import goes with KeyValue. */
    fun reset() {
        running?.cancel()
        resumed = false
        waitingToMove.value = emptyMap()
        _progress.value = null
        _outcome.value = null
    }

    /**
     * Carries on the unfinished import once per sign-in; quiet when it can't run yet, so it tries again next time,
     * and when it moved and failed nothing. What the Outbox sends later still moves.
     */
    fun resume() {
        if (resumed || folders == null || !_progress.compareAndSet(null, PhotoDropProgress())) return
        running = scope.launch {
            val import = try {
                store.read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "couldn't read the unfinished import" }
                null
            }
            if (import == null) {
                _progress.value = null
                return@launch
            }
            when (val outcome = runReporting(import)) {
                is FolderImportOutcome.Blocked, is FolderImportOutcome.FolderMissing -> Unit
                is FolderImportOutcome.Ran -> {
                    resumed = true
                    if (outcome.moved > 0 || outcome.failed > 0) _outcome.value = outcome
                }
                is FolderImportOutcome.Failed -> {
                    resumed = true
                    _outcome.value = outcome
                }
            }
        }
    }

    private suspend fun runReporting(import: UnfinishedImport, before: suspend () -> Unit = {}): FolderImportOutcome = try {
        before()
        run(import)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "import of ${import.root} failed" }
        FolderImportOutcome.Failed(e.message ?: e.toString())
    } finally {
        _progress.value = null
    }

    internal suspend fun run(import: UnfinishedImport): FolderImportOutcome {
        val folders = folders ?: return FolderImportOutcome.Failed("no folders here")
        drive.notReadyNow()?.let { return FolderImportOutcome.Blocked(it) }
        if (isStorageFull()) return FolderImportOutcome.Blocked(BackupPauseReason.StorageFull)
        if (!outboxSync.isCurrentlyOnline()) return FolderImportOutcome.Blocked(BackupPauseReason.NoNetwork)

        val listing = folders.list(import.root) ?: return FolderImportOutcome.FolderMissing(import.root)
        val tally = Tally(listing.files.size)
        val exports = DroppedSource()
        val hasher = AssetHasher(HashedExports(exports, fileOps), fileOps)
        val importSettings = settings().copy(videoQuality = import.videoQuality)
        val uploader = OutboxBackupUploader(fileOps, exports, hasher, BackupRequestBuilder(fileOps, hasher, { importSettings }), outboxSync, uploadService, scope)
        _progress.value = PhotoDropProgress(0, listing.files.size)
        val log = ImportLog(import.root, listing.files).also { it.listed() }

        coroutineScope {
            val toSend = Channel<Pair<DroppedItem, List<ImportFile>>>(DEDUPE_BATCH)
            launch {
                try {
                    for (batch in listing.files.chunked(DEDUPE_BATCH)) readBatch(batch, hasher, tally, log, toSend)
                } finally {
                    toSend.close()
                }
            }
            send(toSend, exports, uploader, tally, log)
        }

        val outcome = FolderImportOutcome.Ran(
            done = listing.done,
            moved = tally.moved,
            uploading = tally.uploading,
            notMedia = tally.notMedia,
            failed = tally.failures.size + listing.unreadable,
            failure = tally.failures.firstOrNull(),
        )
        if (outcome.finished) store.write(null)
        log.finished(outcome)
        Logger.i(tag = TAG) {
            "import ${import.root}: listed ${listing.files.size}, read ${tally.read}, moved ${outcome.moved}, kept ${outcome.notMedia}, " +
                "failed ${outcome.failed}, uploading ${outcome.uploading}"
        }
        return outcome
    }

    private suspend fun readBatch(batch: List<ImportFile>, hasher: AssetHasher, tally: Tally, log: ImportLog, toSend: Channel<Pair<DroppedItem, List<ImportFile>>>) {
        val hashed = mutableListOf<Pair<ImportFile, DroppedItem>>()
        for (file in batch) {
            try {
                val media = mediaOf(file.file, fileOps)
                if (media == null) {
                    tally.count { notMedia++ }
                    settled(tally, 1)
                } else {
                    tally.count { read++ }
                    val reading = TimeSource.Monotonic.markNow()
                    val digest = hasher.digest(file.file.path)
                    log.read(file.file.sizeBytes, reading.elapsedNow())
                    hashed += file to DroppedItem(file.file, media, HashedAsset(listOf(digest)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "couldn't read ${file.file.path}" }
                tally.count { failures += PhotoDropFailure.Said(e.message) }
                settled(tally, 1)
            }
        }
        val byId = hashed.groupBy { it.second.hashed.uniqueId }
        if (byId.isEmpty()) return
        val onServer = dedupe.existing(byId.keys.toList())
        for ((id, copies) in byId) {
            val files = copies.map { it.first }
            if (id in onServer.has || id in onServer.deletedForGood) {
                log.alreadyThere(files.size)
                moveAll(files, tally)
            } else {
                toSend.send(copies.first().second to files)
            }
        }
    }

    /**
     * As a drop hands off: a few at a time, each waited on for its first verdict. Copies of a photo already sent in
     * this run wait for the end, and go the way its first copy went.
     */
    private suspend fun send(
        toSend: Channel<Pair<DroppedItem, List<ImportFile>>>,
        exports: DroppedSource,
        uploader: OutboxBackupUploader,
        tally: Tally,
        log: ImportLog,
    ) =
        coroutineScope {
            val waiting = MutableStateFlow<Map<Uuid, Int>>(emptyMap())
            val wentTo = mutableMapOf<Uuid, Verdict?>()
            val copies = mutableListOf<Pair<Uuid, List<ImportFile>>>()
            val turns = TranscodeTurns()
            // Handed to the Outbox, before their verdict: what the Outbox has but hasn't sent stays few.
            val queued = MutableStateFlow<Set<Uuid>>(emptySet())
            // Taken before a hand-off and given back with its verdict, so workers starting together can't pass the cap.
            val places = Semaphore(MAX_OUTBOX_HANDED_OFF)
            val preparing = MutableStateFlow(0)

            // On each hand-off and verdict rather than on a timer, which a test's clock would run without end.
            suspend fun report() = log.reportIfDue(preparing.value, queued.value.size, uploadService.usersSendsUnderway.first())

            suspend fun handOff(item: DroppedItem, id: Uuid, files: List<ImportFile>) {
                // Settled while in its line: the backup sent the same file meanwhile.
                if (tally.count { wentTo[id] != null }) return
                val isVideo = item.media.type == BackupMediaType.Video
                tally.count { exports.files += (item.file.path to item) }
                var handedOff: Any? = null
                var gaveWay = false
                var placeHeld = false
                while (handedOff == null) {
                    handedOff = try {
                        places.acquire()
                        placeHeld = true
                        val waited = TimeSource.Monotonic.markNow()
                        // Bounded: a send whose upload never reports its end mustn't hold the import for good.
                        withTimeoutOrNull(USERS_SEND_WAIT) { uploadService.usersSendsUnderway.first { !it } }
                            ?: Logger.w(tag = TAG) { "a send of the user's is still underway; carrying on" }
                        waited.elapsedNow().takeIf { it >= NOTICEABLE_WAIT }?.let { log.pausedForUser(it, item.file.name) }
                        log.preparing(id, item.file)
                        preparing.update { it + 1 }
                        val started = TimeSource.Monotonic.markNow()
                        try {
                            val result = if (isVideo) {
                                turns.video { uploader.handOff(item.row(), id, Unguarded) }
                            } else {
                                uploader.handOff(item.row(), id, turns.clip(gaveWay))
                            }
                            log.handedOff(id, item.file, isVideo, started.elapsedNow(), result)
                            report()
                            result
                        } finally {
                            preparing.update { it - 1 }
                        }
                    } catch (e: VideoWorkYieldedException) {
                        // Someone's own video took the transcoder, or a clip met one of ours: start over after it.
                        log.gaveWay(item.file.name, isVideo)
                        places.release()
                        placeHeld = false
                        gaveWay = true
                        if (!isVideo) turns.awaitVideo()
                        VideoCompressionService.foregroundWork.first { it == 0 }
                        null
                    } catch (e: CancellationException) {
                        // Only the import's own end: any other would leave this file waiting and the import never done.
                        currentCoroutineContext().ensureActive()
                        Logger.w(tag = TAG, throwable = e) { "hand-off of ${item.file.path} cancelled" }
                        PhotoDropFailure.Said(e.message)
                    } catch (e: Exception) {
                        Logger.w(tag = TAG, throwable = e) { "couldn't hand off ${item.file.path}" }
                        PhotoDropFailure.Said(e.message)
                    }
                }
                tally.count {
                    exports.files -= item.file.path
                    // Its verdict may have come already.
                    if (handedOff == HandOffResult.Queued && wentTo[id] == null) {
                        queued.update { it + id }
                    } else if (placeHeld) {
                        places.release()
                    }
                }
                if (handedOff != HandOffResult.Queued) {
                    val failure = when (handedOff) {
                        is PhotoDropFailure -> handedOff
                        HandOffResult.ChangedUnderUs -> PhotoDropFailure.ChangedWhileAdding(item.file.name)
                        else -> null
                    }
                    take(id)
                    tally.count {
                        if (failure != null) repeat(files.size) { failures += failure }
                        wentTo[id] = failure?.let { Verdict.Dropped(id, files.size, it) }
                    }
                    waiting.update { it - id }
                    settled(tally, files.size)
                }
                outboxSync.send()
            }

            // Listening before the first hand-off: a small photo's verdict can beat its hand-off's return.
            val listening = launch(start = CoroutineStart.UNDISPATCHED) {
                verdicts.collect { verdict ->
                    val files = waiting.value[verdict.uniqueId] ?: return@collect
                    if (verdict !is Verdict.Retrying) log.verdict(verdict.uniqueId, sent = verdict is Verdict.Sent)
                    report()
                    tally.count {
                        when (verdict) {
                            is Verdict.Sent -> {
                                moved += verdict.moved
                                failures += verdict.failures
                            }
                            is Verdict.Dropped -> repeat(files) { failures += verdict.failure }
                            is Verdict.Retrying -> uploading += files
                        }
                        wentTo[verdict.uniqueId] = verdict
                        if (verdict.uniqueId in queued.value) {
                            queued.update { it - verdict.uniqueId }
                            places.release()
                        }
                    }
                    waiting.update { it - verdict.uniqueId }
                    settled(tally, files)
                }
            }
            // Each kind its own line, so videos in a row never hold up the photos behind them.
            val photos = Channel<Pair<DroppedItem, List<ImportFile>>>(DEDUPE_BATCH)
            // Unbounded, so a long run of videos never stops the photos behind it reaching their line.
            val videos = Channel<Pair<DroppedItem, List<ImportFile>>>(Channel.UNLIMITED)
            // Background video work: someone's own video sent meanwhile stops this transcode rather than wait it out.
            val workers = List(PHOTOS_AT_ONCE) { photos }.plus(videos).map { line ->
                launch(BackgroundVideoWork) { for ((item, files) in line) handOff(item, item.hashed.uniqueId, files) }
            }
            for ((item, files) in toSend) {
                val id = item.hashed.uniqueId
                if (tally.count { id in wentTo }) {
                    copies += id to files
                    continue
                }
                tally.count { wentTo[id] = null }
                waitingToMove.update { it + (id to (it[id].orEmpty() + files).distinct()) }
                // Already queued by an earlier run, it has no verdict coming until its next retry.
                if (outboxSync.pendingUploadType(PhotobaseProtocol.DriveAlias, id) != null) {
                    tally.count {
                        uploading += files.size
                        wentTo[id] = Verdict.Retrying(id)
                    }
                    settled(tally, files.size)
                    continue
                }
                waiting.update { it + (id to files.size) }
                (if (item.media.type == BackupMediaType.Video) videos else photos).send(item to files)
            }
            photos.close()
            videos.close()
            workers.joinAll()
            waiting.first { it.isEmpty() }
            listening.cancel()
            for ((id, files) in copies) {
                when (val first = tally.count { wentTo[id] }) {
                    is Verdict.Sent -> moveAll(files, tally)
                    is Verdict.Retrying -> {
                        waitingToMove.update { it + (id to (it[id].orEmpty() + files).distinct()) }
                        tally.count { uploading += files.size }
                        settled(tally, files.size)
                    }
                    is Verdict.Dropped -> {
                        tally.count { repeat(files.size) { failures += first.failure } }
                        settled(tally, files.size)
                    }
                    null -> settled(tally, files.size)
                }
            }
        }

    // Every Photos upload's verdict passes here, backups' too: most aren't an import's.
    private fun take(id: Uuid): List<ImportFile>? {
        if (id !in waitingToMove.value) return null
        var taken: List<ImportFile>? = null
        waitingToMove.update { waiting ->
            taken = waiting[id]
            waiting - id
        }
        return taken
    }

    private suspend fun moveAll(files: List<ImportFile>, tally: Tally) {
        for (file in files) {
            val failure = move(file)
            tally.count { if (failure == null) moved++ else failures += failure }
        }
        settled(tally, files.size)
    }

    /** Null once moved. */
    private suspend fun move(file: ImportFile): PhotoDropFailure? {
        if (fileOps.moveFile(file.file.path, file.donePath)) return null
        Logger.w(tag = TAG) { "couldn't move ${file.file.path} to ${file.donePath}" }
        return PhotoDropFailure.NotMoved(file.file.name)
    }

    private fun settled(tally: Tally, files: Int) {
        _progress.value = tally.count {
            settled += files
            PhotoDropProgress(settled, total)
        }
    }

    // Counted from the reading, the hand-offs and the verdicts at once.
    private class Tally(val total: Int) : SynchronizedObject() {
        fun <T> count(change: Tally.() -> T): T = synchronized(this) { change() }

        var settled = 0
        var read = 0
        var moved = 0
        var notMedia = 0
        var uploading = 0
        val failures = mutableListOf<PhotoDropFailure>()
    }

    private sealed interface Verdict {
        val uniqueId: Uuid

        data class Sent(override val uniqueId: Uuid, val moved: Int, val failures: List<PhotoDropFailure>) : Verdict

        data class Dropped(override val uniqueId: Uuid, val files: Int, val failure: PhotoDropFailure) : Verdict

        data class Retrying(override val uniqueId: Uuid) : Verdict
    }

    private companion object {
        const val TAG = "FolderImport"
        const val PHOTOS_AT_ONCE = 3
        val USERS_SEND_WAIT = 5.minutes
        val NOTICEABLE_WAIT = 50.milliseconds
    }
}

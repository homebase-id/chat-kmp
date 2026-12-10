package id.homebase.photobase.gallery

import co.touchlab.kermit.Logger
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.FileVersionTag
import id.homebase.api.client.drives.files.PerFileResult
import id.homebase.api.client.drives.files.TombstoneOptions
import id.homebase.core.photobase.PhotobaseProtocol
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * [done] photos went where they were sent; [changedElsewhere] another device had moved or deleted first; [failed] the
 * server refused, or a request after the first didn't get through. [written] are the photos this call moved itself.
 */
data class PhotoMoveResult(
    val done: Int,
    val changedElsewhere: Int = 0,
    val failed: Int = 0,
    val written: Set<Uuid> = emptySet(),
    val moved: Map<Uuid, StatusMove> = emptyMap(),
    /** Left where they were: they'd have shown in no gallery. */
    val kept: Int = 0,
)

data class StatusMove(val from: ArchivalStatus, val to: ArchivalStatus)

/** The server's side of the shelves, answered per file. */
interface PhotoMoveServer {
    suspend fun setArchivalStatus(status: ArchivalStatus, files: List<FileVersionTag>): List<PerFileResult>

    suspend fun softDelete(files: List<FileVersionTag>): List<PerFileResult>

    /** Adds or removes [tag] in each file's local tags, on top of the ones it has. */
    suspend fun setLocalTag(tag: Uuid, on: Boolean, fileIds: List<Uuid>): List<PerFileResult>

    /** Null when the server hasn't the file. */
    suspend fun header(fileId: Uuid): HomebaseFile?
}

class HttpPhotoMoveServer(
    private val files: DriveFileHttpProvider,
    private val headers: DriveFileProvider,
    private val driveId: Uuid = PhotobaseProtocol.DriveAlias,
) : PhotoMoveServer {
    override suspend fun setArchivalStatus(status: ArchivalStatus, files: List<FileVersionTag>) =
        this.files.updateArchivalStatus(driveId, status, files).results

    override suspend fun softDelete(files: List<FileVersionTag>) =
        this.files.softDeleteFiles(driveId, files, TombstoneOptions(keepUniqueId = true)).results

    override suspend fun setLocalTag(tag: Uuid, on: Boolean, fileIds: List<Uuid>): List<PerFileResult> {
        val tags = listOf(tag)
        return this.files.updateLocalTags(driveId, fileIds, add = if (on) tags else emptyList(), remove = if (on) emptyList() else tags).results
    }

    override suspend fun header(fileId: Uuid): HomebaseFile? = headers.getFileHeader(driveId, fileId)
}

/**
 * Moves photos between shelves, and deletes them from the bin for good. Each write names the version the device last
 * synced; a photo another device wrote since is read again, and written once more only if it is still where this
 * device saw it, so another device's move or restore stands.
 */
class PhotoMover(
    private val server: PhotoMoveServer,
    /** The device's copy of the photos with these ids, on any shelf. */
    private val filesOf: suspend (Collection<Uuid>) -> List<HomebaseFile>,
    /** The device's copy of every photo in the bin. */
    private val binned: suspend () -> List<HomebaseFile>,
    /** Asks the drive to sync, so the device's copy catches up with the writes. */
    private val sync: () -> Unit,
) {
    suspend fun move(fileIds: Collection<Uuid>, from: Collection<PhotoShelf>, to: PhotoShelf): PhotoMoveResult =
        write(fileIds, filesOf(fileIds), from.filter { it != to }.flatMap { to.movesFrom(it).toList() }.toMap())

    /** Takes photos out of a phone folder or the apps' band onto the timeline; each keeps its albums. */
    suspend fun toTimeline(fileIds: Collection<Uuid>): PhotoMoveResult = write(fileIds, filesOf(fileIds), TO_TIMELINE)

    /** Puts each photo of a move's [moved] back at the status it had, if it's still where that move put it and in an album. */
    suspend fun putBack(moved: Map<Uuid, StatusMove>): PhotoMoveResult {
        val kept = keeping(moved.filterValues { mayStrand(it.from) }.keys) { strands(moved.getValue(it.fileId).from, it.localTags()) }
        val ids = moved.keys - kept
        return write(ids, filesOf(ids), emptyMap(), back = moved).copy(kept = kept.size)
    }

    suspend fun deleteForGood(fileIds: Collection<Uuid>): PhotoMoveResult = write(fileIds, filesOf(fileIds), DELETE)

    /**
     * Puts [tag] on [fileIds], a heart or an album, or takes it off, wherever each is. No version is checked: a tag is
     * the same whoever set it, and another device's tags on the same photo stand beside this one.
     */
    suspend fun setTag(tag: Uuid, on: Boolean, fileIds: Collection<Uuid>): PhotoMoveResult {
        val kept = if (on || tag == PhotobaseProtocol.FavoriteTag) emptySet() else {
            keeping(filesOf(fileIds).filter { mayStrand(it.archival) }.map { it.fileId }) { strands(it.archival, it.localTags(), leaving = tag) }
        }
        val tally = Tally(goneIsDone = true)
        try {
            for (answer in send((fileIds - kept).distinct(), tally) { server.setLocalTag(tag, on, it) }) {
                when (answer.errorCode) {
                    null -> {
                        tally.done++
                        tally.written += answer.fileId
                    }
                    OdinClientErrorCode.FileNotFound -> tally.changedElsewhere++
                    else -> {
                        tally.failed++
                        Logger.w(tag = TAG) { "photo ${answer.fileId} refused: ${answer.errorCode}" }
                    }
                }
            }
        } finally {
            sync()
        }
        return tally.result().copy(kept = kept.size).also {
            Logger.i(tag = TAG) { "tag $tag ${if (on) "on" else "off"}: ${it.done} done, ${it.changedElsewhere} changed elsewhere, ${it.failed} failed" }
        }
    }

    /** Deletes for good what the bin shows, not what reached the server since. */
    suspend fun empty(): PhotoMoveResult = binned().let { files -> write(files.map { it.fileId }, files, DELETE) }

    /** Each photo with one of [moves]' keys goes to its value, null deleting it for good; one in [back] goes back instead. */
    private suspend fun write(
        fileIds: Collection<Uuid>,
        files: List<HomebaseFile>,
        moves: Map<ArchivalStatus, ArchivalStatus?>,
        back: Map<Uuid, StatusMove> = emptyMap(),
    ): PhotoMoveResult {
        val movesOf = { fileId: Uuid -> back[fileId]?.let { mapOf(it.to to it.from) } ?: moves }
        val tally = Tally(goneIsDone = moves.isNotEmpty() && moves.values.all { it == null })
        val held = files.associateBy { it.fileId }
        val ready = mutableListOf<Write>()
        // Not held (gone, or a header that won't parse), or maybe this phone's own last write not synced back yet:
        // the server says where it is.
        val unsure = mutableListOf<Uuid>()
        for (fileId in fileIds.distinct()) {
            val file = held[fileId]
            val versionTag = file?.fileMetadata?.versionTag
            val moving = movesOf(fileId)
            when {
                file != null && file.fileState != FileState.Active -> tally.gone(1)
                file != null && versionTag != null && file.archival in moving -> {
                    tally.seen[fileId] = file.archival
                    ready += tally.plan(FileVersionTag(fileId, versionTag), file.archival, moving.getValue(file.archival))
                }
                else -> unsure += fileId
            }
        }
        ready += reconsider(unsure, movesOf, tally)
        if (ready.isEmpty()) return tally.result()
        try {
            val again = sendAll(ready, movesOf, tally)
            if (again.isNotEmpty()) sendAll(again, movesOf, tally, retry = false)
        } finally {
            sync()
        }
        return tally.result().also {
            Logger.i(tag = TAG) { "${if (tally.goneIsDone) "deleted for good" else if (back.isNotEmpty()) "put back" else moves}: ${it.done} done, ${it.changedElsewhere} changed elsewhere, ${it.failed} failed" }
        }
    }

    /** One call per status the photos go to; returns the photos to send again. */
    private suspend fun sendAll(writes: List<Write>, moves: (Uuid) -> Map<ArchivalStatus, ArchivalStatus?>, tally: Tally, retry: Boolean = true): List<Write> =
        writes.groupBy({ it.to }, { it.file }).flatMap { (to, files) ->
            answer(send(files, tally) { batch -> to?.let { server.setArchivalStatus(it, batch) } ?: server.softDelete(batch) }, moves, tally, retry)
        }

    /** Sends [files] a batch at a time; one that fails after others went through fails the rest, not the call. */
    private suspend fun <T> send(files: List<T>, tally: Tally, call: suspend (List<T>) -> List<PerFileResult>): List<PerFileResult> {
        val answers = mutableListOf<PerFileResult>()
        for (batch in files.chunked(DriveFileHttpProvider.FILE_BATCH)) {
            try {
                answers += call(batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (answers.isEmpty() && tally.written.isEmpty()) throw e
                Logger.w(tag = TAG, throwable = e) { "${files.size - answers.size} photos not sent" }
                tally.failed += files.size - answers.size
                break
            }
        }
        return answers
    }

    /** Tallies [answers]; returns the files to send again at the version the server has now. */
    private suspend fun answer(answers: List<PerFileResult>, moves: (Uuid) -> Map<ArchivalStatus, ArchivalStatus?>, tally: Tally, retry: Boolean = true): List<Write> {
        val mismatched = mutableListOf<Uuid>()
        for (answer in answers) {
            when (answer.errorCode) {
                null -> {
                    tally.done++
                    tally.written += answer.fileId
                }
                OdinClientErrorCode.FileNotFound, OdinClientErrorCode.CannotUpdateNonActiveFile -> tally.gone(1)
                OdinClientErrorCode.VersionTagMismatch -> if (retry) mismatched += answer.fileId else tally.changedElsewhere++
                else -> {
                    tally.failed++
                    Logger.w(tag = TAG) { "photo ${answer.fileId} refused: ${answer.errorCode}" }
                }
            }
        }
        return reconsider(mismatched, moves, tally)
    }

    /**
     * Tallies each photo by where the server has it; returns those still to move, at the version it has now. A
     * lookup that fails once something was written counts as failed, so the call doesn't throw away what went.
     */
    private suspend fun reconsider(fileIds: List<Uuid>, movesOf: (Uuid) -> Map<ArchivalStatus, ArchivalStatus?>, tally: Tally): List<Write> {
        if (fileIds.isEmpty()) return emptyList()
        val permits = Semaphore(HEADER_READS)
        val headers = coroutineScope {
            fileIds.map { fileId -> async { permits.withPermit { lookUp(fileId) } } }.awaitAll()
        }
        val still = mutableListOf<Write>()
        for ((fileId, header) in fileIds.zip(headers)) {
            val now = header.getOrElse { e ->
                if (tally.written.isEmpty()) throw e
                Logger.w(tag = TAG, throwable = e) { "photo $fileId not looked up" }
                tally.failed++
                continue
            }
            val versionTag = now?.fileMetadata?.versionTag
            val moves = movesOf(fileId)
            // Where this device saw it, if it did: only a photo still there is written, and only its own place is done.
            val seen = tally.seen[fileId]
            when {
                now == null || now.fileState != FileState.Active -> tally.gone(1)
                !tally.goneIsDone && if (seen != null) now.archival == moves[seen] else now.archival in moves.values -> tally.done++
                versionTag != null && now.archival in moves && (seen == null || now.archival == seen) ->
                    still += tally.plan(FileVersionTag(fileId, versionTag), now.archival, moves.getValue(now.archival))
                else -> tally.changedElsewhere++
            }
        }
        return still
    }

    // The server's copy decides, since the device's may not have the last tag or move yet; one not looked up stays.
    private suspend fun keeping(fileIds: Collection<Uuid>, strands: (HomebaseFile) -> Boolean): Set<Uuid> =
        fileIds.filterTo(HashSet()) { lookUp(it).fold({ now -> now != null && now.fileState == FileState.Active && strands(now) }, { true }) }

    private suspend fun lookUp(fileId: Uuid): Result<HomebaseFile?> = try {
        Result.success(server.header(fileId))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private class Write(val file: FileVersionTag, val to: ArchivalStatus?)

    private class Tally(val goneIsDone: Boolean) {
        val seen = mutableMapOf<Uuid, ArchivalStatus>()
        var done = 0
        var changedElsewhere = 0
        var failed = 0
        val written = mutableSetOf<Uuid>()
        private val planned = mutableMapOf<Uuid, StatusMove>()

        fun plan(file: FileVersionTag, from: ArchivalStatus, to: ArchivalStatus?): Write {
            to?.let { planned[file.fileId] = StatusMove(from, it) }
            return Write(file, to)
        }

        // Gone is what deleting for good wanted; for a move, another device deleted it first.
        fun gone(count: Int) {
            if (goneIsDone) done += count else changedElsewhere += count
        }

        fun result() = PhotoMoveResult(done, changedElsewhere, failed, written.toSet(), planned.filterKeys { it in written })
    }

    private companion object {
        const val TAG = "PhotoMover"
        val DELETE: Map<ArchivalStatus, ArchivalStatus?> = PhotoShelf.Bin.statuses.associateWith { null }
        val TO_TIMELINE: Map<ArchivalStatus, ArchivalStatus?> = (PhotoShelf.Library.statuses - PhotoShelf.Library.status).associateWith { PhotoShelf.Library.status }
        const val HEADER_READS = 8
    }
}

package id.homebase.core.moments.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.files.withoutInternalDescriptors
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.QueryBatch
import id.homebase.chat.moments.MomentCopyItem
import id.homebase.chat.moments.MomentCopyOutcome
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.util.receivedSaveName
import id.homebase.api.image.ImageMetadata
import id.homebase.photobase.backup.LibraryFacts
import id.homebase.photobase.backup.PhotoContent
import id.homebase.photobase.backup.captureTimeMs
import id.homebase.photobase.backup.StoredMomentCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlin.uuid.Uuid

/** The Moments app's moments into Photos' album "Old Moments", one Photos file per photo or video (UPLOADS.md section 5). */
@OptIn(ExperimentalCoroutinesApi::class)
class OldMomentsToPhotos(
    private val databaseManager: DatabaseManager,
    private val credentialsManager: CredentialsManager,
    private val payloadReader: PayloadReader,
    private val momentsMounted: Flow<Boolean>,
    private val eventBus: EventBus,
    private val photosSetUp: Flow<Boolean>,
    private val photosReadyNow: suspend () -> Boolean,
    private val copy: suspend (StoredMomentCopy, MomentCopyItem) -> MomentCopyOutcome,
    private val send: suspend () -> Unit,
    private val scope: CoroutineScope,
) {
    private val momentsDrive = momentsLabeledDrive.drive.alias
    private var started = false

    fun start() {
        if (started) return
        started = true
        val momentsSynced = eventBus.events
            .filter { it is BackendEvent.DriveEvent.Stopped && it.driveId == momentsDrive && it.totalCount > 0 }
            .map { }
        scope.launch {
            // collectLatest: a run stops when Photos or the Moments drive goes away.
            combine(momentsMounted, photosSetUp) { mounted, setUp -> mounted && setUp }
                .distinctUntilChanged()
                .collectLatest { runs ->
                    if (!runs) return@collectLatest
                    // A new sign-in, which repeats set up, asks for another run: stopping this one could leave a copy without its album.
                    merge(photosSetUp.filter { it }.map { }, momentsSynced).conflate().collect {
                        try {
                            run()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.w(tag = TAG, throwable = e) { "old moments into Photos failed" }
                        }
                    }
                }
        }
    }

    internal suspend fun run() = copyAll(moments())

    /** Copies what isn't yet; one that fails is tried again on the next run. */
    internal suspend fun copyAll(moments: List<HomebaseFile>) {
        val done = lines().toMutableSet()
        val before = done.size
        val waiting = moments.asSequence().flatMap(::oldMomentCopies).filter { (stored, _) -> stored.doneKey !in done }.toList()
        // Last: it asks the server for Photos' keys.
        if (waiting.isEmpty() || !photosReadyNow()) return
        for ((stored, fallback) in waiting) {
            val outcome = try {
                copy(stored, fallback)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "old moment ${stored.momentId} ${stored.payload.key}: tried again later" }
                continue
            }
            Logger.i(tag = TAG) { "old moment ${stored.momentId} ${stored.payload.key}: $outcome" }
            done += stored.doneKey
            databaseManager.keyValue.upsertValue(DONE_KEY, done.joinToString("\n").encodeToByteArray())
        }
        // Tags and downloaded copies wait in the outbox.
        if (done.size > before) send()
    }

    private val StoredMomentCopy.doneKey get() = "$momentId/${payload.key}"

    internal fun oldMomentCopies(file: HomebaseFile): List<Pair<StoredMomentCopy, MomentCopyItem>> {
        val momentId = file.fileMetadata.appData.uniqueId ?: return emptyList()
        val all = file.fileMetadata.payloads.orEmpty()
        val content = file.fileMetadata.appData.content?.let { runCatching { OdinSystemSerializer.deserialize<MomentPostContent>(it) }.getOrNull() }
        val encrypted = file.serverFileIsEncrypted
        return all.withoutInternalDescriptors().filter { it.isImage() || it.isVideo() }.map { payload ->
            val metadata = content?.mediaInfo?.get(payload.key)?.toImageMetadata()
            val dateMs = captureTimeMs(metadata, file.sqlUserDateMs())
            val stored = StoredMomentCopy(
                momentId = momentId,
                sourceDriveId = momentsDrive,
                sourceFileId = file.fileId,
                fileKey = file.keyHeader,
                isEncrypted = encrypted,
                payload = payload,
                others = all,
                userDateMs = dateMs,
                content = PhotoContent.of(metadata, LibraryFacts(fromApp = true)),
                tiny = payload.previewThumbnail?.toEmbeddedThumb() ?: file.fileMetadata.appData.previewThumbnail,
            )
            val keyHeader = if (encrypted) payload.keyHeaderIn(file.keyHeader) else KeyHeader.empty()
            stored to MomentCopyItem(
                albumId = OLD_MOMENTS_ALBUM,
                albumName = OLD_MOMENTS_ALBUM_NAME,
                sourceHash = null,
                sourceMessageId = momentId,
                payloadKey = payload.key,
                sentAtMs = dateMs,
                fileName = payload.receivedSaveName(dateMs),
                write = { path -> payloadReader.writePlayable(PayloadLocation.Own(momentsDrive, file.fileId), payload, keyHeader, path, cache = false) },
            )
        }
    }

    private fun MediaInfo.toImageMetadata() = ImageMetadata(
        capturedAt = capturedAtLocal?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() },
        captureUtcOffset = captureUtcOffsetSeconds?.let { runCatching { UtcOffset(seconds = it) }.getOrNull() },
        latitude = latitude,
        longitude = longitude,
        altitudeMeters = altitudeMeters,
        cameraMake = cameraMake,
        cameraModel = cameraModel,
    )

    private suspend fun moments(): List<HomebaseFile> {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return emptyList()
        val files = mutableListOf<HomebaseFile>()
        var cursor: QueryBatchCursor? = null
        do {
            val page = QueryBatch(identityId).queryBatchAsync(
                dbm = databaseManager,
                driveId = momentsDrive,
                noOfItems = PAGE,
                cursor = cursor,
                sortOrder = QueryBatchSortOrder.NewestFirst,
                sortField = QueryBatchSortField.CreatedDate,
                fileSystemType = 0,
                filetypesAnyOf = listOf(MomentsProtocol.MomentPostFileType),
            )
            files += page.records.filterNot { it.isSoftDeleted() }
            cursor = page.cursor
        } while (page.hasMoreRows)
        return files
    }

    private suspend fun lines(): List<String> =
        databaseManager.keyValue.selectByKey(DONE_KEY) { _, data -> data }?.decodeToString()
            ?.lines()?.filter { it.isNotBlank() }.orEmpty()

    companion object {
        private const val TAG = "OldMomentsToPhotos"
        private const val PAGE = 500
        const val OLD_MOMENTS_ALBUM_NAME = "Old Moments"
        // The same album on every device.
        val OLD_MOMENTS_ALBUM: Uuid = Uuid.parse("6f1d0a3e-5b7c-4e2a-9d41-0c8b2f7e3a15")
        // In the Moments namespace (MomentsPreferences): "<moment id>/<payload key>" in Photos, on this device.
        private val DONE_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0205")
    }
}

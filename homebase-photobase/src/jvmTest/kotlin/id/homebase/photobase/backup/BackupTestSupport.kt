package id.homebase.photobase.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.notifications.ScheduledPushNotificationProvider
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.DeviceBackupAsset
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.PhotobaseConfigFile
import id.homebase.photobase.PhotobaseRecord
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

internal fun jpeg(width: Int, height: Int): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    for (x in 0 until width) for (y in 0 until height) image.setRGB(x, y, (x * 31 + y * 17) and 0xFFFFFF)
    return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
}

internal fun testDatabase(): DatabaseManager = DatabaseManager(
    driverProvider = { JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) },
    dispatcher = Dispatchers.Unconfined,
    readDispatcher = Dispatchers.Unconfined,
)

internal fun asset(id: String, createdAtMs: Long = 1000, modifiedAtMs: Long = 1000, mediaType: BackupMediaType = BackupMediaType.Image) =
    DeviceAsset(id, mediaType, createdAtMs, modifiedAtMs, sizeBytes = 10)

internal fun fullListing(vararg assets: DeviceAsset, checkpoint: Map<String, String> = mapOf("volume" to "1")) = DeviceChanges(
    assets = assets.toList(),
    deletedIds = emptyList(),
    newCheckpoint = checkpoint,
    listing = assets.mapTo(mutableSetOf()) { it.id }.let { DeviceListing(it, it) },
)

internal class FakeSource(var next: DeviceChanges = fullListing()) : DeviceChangeSource {
    val checkpointsSeen = mutableListOf<Map<String, String>>()
    val listingsAsked = mutableListOf<Boolean>()
    var duringChanges: suspend () -> Unit = {}
    var failure: Exception? = null
    val onlyInCloud = mutableSetOf<String>()
    val onACardThatIsOut = mutableSetOf<String>()
    val exportsAsked = mutableListOf<String>()
    /** Holds a run in its scan until completed, so a test can act while it's going. */
    var scanGate: CompletableDeferred<Unit>? = null

    override suspend fun changes(checkpoint: Map<String, String>, albumIds: Set<String>, wantListing: Boolean): DeviceChanges {
        checkpointsSeen += checkpoint
        listingsAsked += wantListing
        scanGate?.await()
        failure?.let { throw it }
        duringChanges()
        // A delta lists every id only when asked; a full scan (iOS album choices, a new MediaStore version) always does.
        return if (wantListing || checkpoint.isEmpty()) next else next.copy(listing = null)
    }

    override suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset {
        exportsAsked += assetId
        if (assetId in onACardThatIsOut) throw StorageOutException()
        if (assetId in onlyInCloud && currentCoroutineContext()[NoCloudDownloads] != null) throw AssetNotOnDeviceException()
        return ExportedAsset(listOf(ExportedPart(ExportedPartRole.Primary, assetId, "image/jpeg", isTemporary = false)), assetId)
    }

    override suspend fun albums(): List<DeviceAlbum> = emptyList()
}

internal class FakeProbe(
    var access: LibraryAccess = LibraryAccess.Full,
    var state: DeviceState = DeviceState(hasNetwork = true, isUnmetered = true, isCharging = true, isBatteryLow = false, isLowPowerMode = false),
    var locationsWithheld: Boolean = false,
) : BackupDeviceProbe {
    override suspend fun state() = state
    override suspend fun isUnmetered() = state.isUnmetered
    override fun libraryAccess() = access
    override fun photoLocationsWithheld() = locationsWithheld
}

/** A hand-off with nothing to guard, as the run passes for a video or a test that has no clip. */
internal suspend fun BackupUploader.handOff(row: DeviceBackupAsset, uniqueId: Uuid) = handOff(row, uniqueId, Unguarded)

/** Answers like the real Outbox would: through the event bus, after [sendTime] of virtual time. */
internal class FakeUploader(
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
    private val sendTime: Duration = 1.seconds,
) : BackupUploader {
    val handedOff = mutableListOf<String>()
    var result: (DeviceBackupAsset) -> HandOffResult = { HandOffResult.Queued }
    var sendsComplete = true
    /** As encrypting a photo or transcoding a video takes. */
    var handOffTime: (DeviceBackupAsset) -> Duration = { Duration.ZERO }
    var sendsFail = false
    var stillSending = false
    /** Answers before handOff returns, as a busy Outbox can for a small photo. */
    var answersBeforeReturning = false
    var kicks = 0
    /** Holds every hand-off until completed, like a long transcode; one that ignores cancel, like a stuck ffmpeg. */
    var handOffGate: CompletableDeferred<Unit>? = null
    var markedBackground = false
    /** Rows whose hand-off goes through the run's guard, as a Live or motion photo's clip transcode does. */
    var transcodes = false
    var beforeTranscode: suspend (DeviceBackupAsset) -> Unit = {}
    var duringTranscode: suspend (DeviceBackupAsset) -> Unit = {}
    val pastGiveWay = mutableListOf<String>()
    /** Rows the guard held back: their clip had stopped the app before. */
    val clipsHeld = mutableListOf<String>()
    override var outlivesProcess = false
    override var maxHandedOff = MAX_OUTBOX_HANDED_OFF

    override suspend fun handOff(row: DeviceBackupAsset, uniqueId: Uuid, transcoding: TranscodeGuard): HandOffResult {
        handedOff += row.deviceAssetId
        delay(handOffTime(row))
        handOffGate?.let { gate -> withContext(NonCancellable) { gate.await() } }
        markedBackground = currentCoroutineContext()[id.homebase.api.video.BackgroundVideoWork.Key] != null
        val outcome = if (transcodes) {
            transcoding.giveWayIfBusy()
            pastGiveWay += row.deviceAssetId
            beforeTranscode(row)
            transcoding { duringTranscode(row); result(row) } ?: HandOffResult.Queued.also { clipsHeld += row.deviceAssetId }
        } else {
            result(row)
        }
        if (outcome == HandOffResult.Queued && sendsComplete && answersBeforeReturning) {
            eventBus.emit(BackendEvent.OutboxEvent.ItemStarted(PhotobaseProtocol.DriveAlias, uniqueId))
            eventBus.emit(BackendEvent.OutboxEvent.ItemCompleted(PhotobaseProtocol.DriveAlias, uniqueId))
            delay(1)
        } else if (outcome == HandOffResult.Queued && sendsComplete) {
            scope.launch {
                delay(sendTime)
                eventBus.emit(BackendEvent.OutboxEvent.ItemStarted(PhotobaseProtocol.DriveAlias, uniqueId))
                if (sendsFail) {
                    eventBus.emit(BackendEvent.OutboxEvent.ItemFailed(PhotobaseProtocol.DriveAlias, uniqueId))
                } else {
                    eventBus.emit(BackendEvent.OutboxEvent.ItemCompleted(PhotobaseProtocol.DriveAlias, uniqueId))
                }
            }
        }
        return outcome
    }

    override suspend fun stillSending(rows: Map<DeviceBackupAsset, Uuid>): Set<Uuid> = if (stillSending) rows.values.toSet() else emptySet()

    override suspend fun kick() {
        kicks++
    }
}

internal class RecordingTriggers : BackupTriggers {
    var otherPushes = false
    override val usesOtherPushes: Boolean get() = otherPushes

    val armed = mutableListOf<BackupSettings>()
    val wakes = mutableListOf<Duration>()
    var takesUserRuns = true
    var userRuns = 0
    var rescans = false
    var continuations = 0
    val continuationDelays = mutableListOf<Duration>()

    override fun continueSoon(settings: BackupSettings, after: Duration) {
        continuations++
        continuationDelays += after
    }

    override val rescansAfterBackgroundWake: Boolean get() = rescans

    override fun rearm(settings: BackupSettings) {
        armed += settings
    }

    override suspend fun onWake(remaining: Duration, run: suspend (BackupRunRequest) -> Unit) {
        wakes += remaining
    }

    var userRunInApp: (suspend () -> Unit)? = null

    override fun startUserRequestedRun(settings: BackupSettings, progress: Flow<Float>, runInApp: suspend () -> Unit): Boolean {
        userRuns++
        userRunInApp = runInApp
        return takesUserRuns
    }

    var keepsAppForVideo = false
    var videoKeeps = 0

    var keepingAppFails: Exception? = null

    var heldVideo: Uuid? = null

    override fun keepAppRunningForVideo(settings: BackupSettings, video: Uuid): Boolean {
        videoKeeps++
        keepingAppFails?.let { throw it }
        if (keepsAppForVideo) heldVideo = video
        return keepsAppForVideo
    }

    var videoKeepsStopped = 0

    override fun stopKeepingAppRunning() {
        videoKeepsStopped++
        heldVideo = null
    }

    var videoHeldWhenKilled: Uuid? = null

    override fun takeVideoHeldWhenKilled(): Uuid? = videoHeldWhenKilled.also { videoHeldWhenKilled = null }

    override fun batteryGuidance(): BatteryGuidance? = null
}

internal object OfflineUploader : OutboxUploader {
    override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) = error("offline")
}

/**
 * Without [probe], as on desktop where backup doesn't run: what a settings change does shows in [triggers]. With one,
 * a run that only reports status, so what [probe] says reaches [PhotoBackupController.status].
 */
internal fun backupController(
    db: DatabaseManager,
    triggers: BackupTriggers,
    scope: CoroutineScope,
    probe: BackupDeviceProbe? = null,
): PhotoBackupController {
    val eventBus = EventBus()
    val push = BackupPushSchedule(
        ScheduledPushNotificationProvider(HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) }), CredentialsManager()),
        OutboxSync(db, OfflineUploader, eventBus, scope).also { it.setOnline(false) },
    ) { 1_000 }
    val configFile = PhotobaseConfigFile(
        PhotobaseRecord(
            getFileHeaderByUid = { _, _ -> null },
            uploadFile = { error("nothing to save") },
            updateFileByUniqueId = { error("nothing to update") },
            softDelete = { _, _ -> error("nothing to delete") },
        ),
    )
    val ledger = BackupLedger(db.deviceBackup) { 1_000 }
    val results = BackupOutboxResults(ledger, eventBus, PhotobaseProtocol.DriveAlias, scope)
    val store = BackupSettingsStore(db)
    val run = probe?.let {
        val source = FakeSource()
        PhotoBackupRun(
            settings = { store.settings.value },
            ledger = ledger,
            source = source,
            hasher = AssetHasher(HashedExports(source, NoFileOps), NoFileOps),
            dedupe = { OnServer(emptySet()) },
            uploader = FakeUploader(eventBus, scope),
            results = results,
            probe = it,
            auth = { true },
            scheduler = triggers,
            isStorageFull = { false },
        )
    }
    return PhotoBackupController(run, store, push, configFile, results, triggers, scope)
}

internal object NoFileOps : FileOperationsProvider {
    override fun openFileInput(path: String) = error("not used")
    override suspend fun readFileBytes(path: String): ByteArray = error("not used")
    override fun deleteTempFile(path: String) = true
    override fun getCacheDirectory() = error("not used")
    override fun getFileSize(path: String) = error("not used")
    override suspend fun writeBytesToTempFile(bytes: ByteArray, prefix: String, suffix: String): String = error("not used")
    override suspend fun writeBytesToShareOutboundFile(bytes: ByteArray, suffix: String): String = error("not used")
    override suspend fun writeStream(path: String, data: Flow<ByteArray>) = error("not used")
}

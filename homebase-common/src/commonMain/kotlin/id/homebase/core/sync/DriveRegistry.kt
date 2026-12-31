package id.homebase.core.sync

import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.isRecoverablePermissionFailure
import id.homebase.api.client.isTransientNetworkFailure
import id.homebase.api.client.isUnauthorized
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.coroutines.supervisedScope
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.retiredDrives
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

/** With [hasServerAnswer], [drives] has everything the server's registry lists, too. */
data class Bootstrap(val drives: List<LabeledDrive>, val hasServerAnswer: Boolean)

/**
 * Cross-device registry of optional drives (feed, vault, …) that this identity has
 * activated.
 *
 * **Storage model.** A single file on the user's Chat drive:
 * - `driveId = SystemDriveConstants.chatDrive.alias`
 * - `fileType = RegistryDriveFileType` (4242)
 * - `uniqueId = REGISTRY_UNIQUE_ID` (a fixed well-known constant, one file per identity)
 * - `appData.content = OdinSystemSerializer.serialize(List<LabeledDrive>)`
 *
 * Add/remove mutate the list and write back the whole file via
 * `updateFileByUniqueId` with the current `versionTag` — the file itself is never
 * deleted. Concurrent edits from two devices land as `VersionTagMismatch`; the
 * loser re-fetches and retries, merging its delta into the winner's list.
 *
 * **Why a single list file instead of one file per drive.** The Homebase sync
 * engine propagates UPDATES to files via `BatchReceived`, but a hard-deleted file
 * simply vanishes on the server — other devices never see a tombstone. A per-drive
 * design means "unmount" doesn't propagate. Treating the registry as a single file
 * whose content mutates sidesteps that: every add/remove is a content update, and
 * updates propagate the same way a chat message does.
 *
 * **Reads are offline-safe.** [loadDrives] queries the local SQLDelight index, which
 * the Chat-drive sync pipeline populates decrypted (see
 * `ServerFile.decryptAppData`). No HTTP.
 *
 * **Cross-device propagation.** [start] launches an observer on the [EventBus] that
 * diffs the local index against an in-memory set whenever a Chat-drive batch
 * carrying the registry file arrives. Newly-appearing drives trigger [onMount];
 * disappearing ones trigger [onUnmount].
 *
 * Mandatory drives (chat, contacts, profile) are hardcoded in `mandatorySyncDrives`
 * and are never stored here. See `ADDING_ADDON_APPS.md §"Mandatory vs Optional Drives"`.
 */
class DriveRegistry(
    private val credentialsManager: CredentialsManager,
    private val databaseManager: DatabaseManager,
    // Function-type dependencies for the write path — kept narrow so tests can pass
    // in-memory fakes without standing up the full HTTP stack. The Koin factory wires
    // these to DriveFileProvider::getFileHeaderByUid, DriveUploadProvider::uploadFile,
    // and DriveUploadProvider::updateFileByUniqueId respectively.
    private val getFileHeaderByUid: suspend (driveId: Uuid, uniqueId: Uuid) -> HomebaseFile?,
    private val uploadFile: suspend (UploadFileRequest) -> Unit,
    private val updateFileByUniqueId: suspend (UpdateFileByUniqueIdRequest) -> Unit,
    private val eventBus: EventBus,
    // Null only when the identity itself says there's no registry file: a proxy's 404 throws.
    private val findFileHeaderByUid: suspend (driveId: Uuid, uniqueId: Uuid) -> HomebaseFile? = getFileHeaderByUid,
    // Scope for the BatchReceived observer. Defaults to a named, supervised scope whose
    // fallback CoroutineExceptionHandler keeps an observer crash (e.g. a transient
    // network error) from taking down the process — the SupervisorJob alone wouldn't
    // (it only stops siblings cancelling; an uncaught child still reaches the thread's
    // uncaught handler). Tests pass `backgroundScope` from `runTest` so virtual-time
    // helpers (advanceUntilIdle) see the observer coroutine.
    private val scope: CoroutineScope = supervisedScope("drive-registry"),
) {
    private val stateMutex = Mutex()
    private var observerJob: Job? = null

    private val bootstrapMutex = Mutex()
    private var bootstrapInFlight: CompletableDeferred<Bootstrap>? = null

    /**
     * Id-set of drives last surfaced to callers. The diff baseline for the observer.
     * Guarded by [stateMutex].
     */
    private var currentDriveIds: Set<Uuid> = emptySet()

    /**
     * Optional drives currently registered by this identity. Pure local-DB read — safe
     * offline. Returns an empty list when no registry file exists yet (fresh install)
     * or when credentials aren't active.
     */
    suspend fun loadDrives(): List<LabeledDrive> = loadLocalRegistry() ?: emptyList()

    private fun List<LabeledDrive>.inUse() = filter { it.drive.alias !in retiredDrives }

    // Null = no registry row locally, which is "not synced yet", never "no drives": the file is
    // never deleted.
    private suspend fun loadLocalRegistry(): List<LabeledDrive>? = loadWholeLocalRegistry()?.inUse()

    private suspend fun loadWholeLocalRegistry(): List<LabeledDrive>? = localRegistryFile()?.let { parseRegistryContent(it) }

    private suspend fun localRegistryFile(): HomebaseFile? {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return null
        return databaseManager.driveMainIndex.selectHomebaseFileByUnique(
            identityId, SystemDriveConstants.chatDrive.alias, REGISTRY_UNIQUE_ID,
        )
    }

    suspend fun hasDrive(driveId: Uuid): Boolean =
        loadDrives().any { it.drive.alias == driveId }

    /**
     * Resolve the registry on login by reconciling the local index with the server.
     * Reads the local index (fast, offline-safe) AND issues a single `findFileHeaderByUid`
     * HTTP call for the authoritative server copy, returning the **union** of the two.
     * Only the identity's own "there's none" is an answer; a proxy's 404 is a failed fetch.
     * On any fetch failure (offline) or when the server has no registry file, falls back
     * to the local list — so a failed fetch never drops the user's drives.
     *
     * Reconciling is what lets a drive activated on ANOTHER device be mounted here at
     * login: it's in the server registry file but not necessarily in this device's local
     * index yet. Returning the local list and never reconciling left such a device stuck
     * on its stale cache until some later chat-drive sync happened to redeliver the
     * registry file.
     *
     * Callers should pass the result to both [AuthConnectionCoordinator.connect] (so the
     * WS subscribes to the full set on the first connect) and [start]'s `initialBaseline`
     * (so the observer doesn't fire spurious onMount when the chat-drive sync later writes
     * the same file into the local index).
     *
     * [deferServerReconcile] serves the local set immediately when the local registry can be read, also when
     * it lists nothing, and does NO network at all, leaving the reconciliation to a later
     * [reconcileWithServer]. Only the connect sequence passes it — everything downstream
     * of `bootstrap()` there (WS connect, profile load) is otherwise queued behind a
     * round-trip on every single login. With no local registry it serves nothing only once the server
     * has said it has none; an unreadable one still asks.
     *
     * Concurrent callers (AuthConnectionCoordinator and VaultViewModel both fire
     * `bootstrap()` on fresh login within ~100 ms) share a single in-flight result:
     * the second caller awaits the first's deferred instead of issuing its own server
     * round-trip. Once the in-flight call completes the deferred is cleared, so a
     * subsequent call (e.g. after the local DB becomes populated) runs fresh. The
     * [deferServerReconcile] fast path does no network and so never joins that group.
     */
    suspend fun bootstrap(deferServerReconcile: Boolean = false): Bootstrap {
        if (deferServerReconcile) {
            val file = localRegistryFile()
            // A file that can't be read is no answer: asking is how that device gets its drives.
            val listed = if (file != null) readRegistryContent(file) else emptyList<LabeledDrive>().takeIf { serverSaidItHasNone() }
            if (listed != null) {
                val local = listed.inUse()
                Logger.i(tag = TAG) {
                    "bootstrap() served ${local.size} local drive(s), server reconcile deferred"
                }
                return Bootstrap(local, hasServerAnswer = false)
            }
        }
        val (deferred, isLeader) = bootstrapMutex.withLock {
            val existing = bootstrapInFlight
            if (existing != null) {
                existing to false
            } else {
                val fresh = CompletableDeferred<Bootstrap>()
                bootstrapInFlight = fresh
                fresh to true
            }
        }
        if (!isLeader) {
            Logger.i(tag = TAG) { "bootstrap() coalesced onto in-flight call — awaiting result" }
            return deferred.await()
        }
        try {
            val result = runBootstrap()
            deferred.complete(result)
            return result
        } catch (t: Throwable) {
            // Includes CancellationException — followers share the same fate.
            deferred.completeExceptionally(t)
            throw t
        } finally {
            withContext(NonCancellable) {
                bootstrapMutex.withLock {
                    if (bootstrapInFlight === deferred) bootstrapInFlight = null
                }
            }
        }
    }

    private suspend fun runBootstrap(): Bootstrap {
        Logger.i(tag = TAG) { "bootstrap() begin" }
        val localOrNull = loadLocalRegistry()
        val local = localOrNull ?: emptyList()
        Logger.i(tag = TAG) {
            "bootstrap local-DB returned ${local.size} drive(s) (fileExists=${localOrNull != null})"
        }

        // Always reconcile against the server, even when the local cache is non-empty.
        // The local index is only as fresh as the last chat-drive sync delivered: a drive
        // activated on ANOTHER device lives in the server registry file but may not be in
        // this device's local index yet, and nothing would mount it at login. (Returning
        // local-when-non-empty was the reconciliation bug — a stale cache never caught up
        // until some later chat-drive sync happened to redeliver the registry file.)
        val answer = fetchServerRegistryFile()
        val serverFile = answer.getOrNull()
        if (serverFile != null) storeLocallyIfMissing(serverFile)
        val server = serverFile?.let { parseDrivesInUse(it) }

        if (server == null) {
            // Offline / fetch error / no registry file on the server yet. Trust the local
            // cache (empty on a fresh install — the observer picks the file up on the first
            // chat-drive sync). Offline-safe: a failed fetch never drops the user's drives.
            Logger.i(tag = TAG) { "bootstrap() end (local-only, ${local.size} drive(s))" }
            return Bootstrap(local, hasServerAnswer = answer.isSuccess)
        }

        // Union local with the server list so a drive activated elsewhere (server-only, not
        // yet synced locally) is mounted at login, while a drive just activated on THIS
        // device (local-only, not yet reflected by a stale server replica read) is never
        // dropped. The post-login observer ([start]/[reconcile]) keeps the two converging
        // thereafter, including propagating removals once the local index catches up.
        val merged = unionByAlias(local, server)
        Logger.i(tag = TAG) {
            "bootstrap() end (reconciled local=${local.size} + server=${server.size} -> ${merged.size} drive(s))"
        }
        return Bootstrap(merged, hasServerAnswer = true)
    }

    /** Whether the server's registry lists [driveId]; throws when the server can't be asked or its registry can't be read. */
    suspend fun serverHasDrive(driveId: Uuid): Boolean {
        val file = askServerForRegistryFile() ?: return false
        val content = checkNotNull(file.fileMetadata.appData.content) { "The registry file has no content" }
        return OdinSystemSerializer.deserialize<List<LabeledDrive>>(content).any { it.drive.alias == driveId }
    }

    /** Null in it when the server has none. */
    private suspend fun fetchServerRegistryFile(): Result<HomebaseFile?> = try {
        Result.success(askServerForRegistryFile())
    } catch (e: CancellationException) {
        // Don't swallow cancellation — let the caller's scope tear down cleanly.
        throw e
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "registry server fetch failed — local registry stands" }
        Result.failure(e)
    }

    /** The server's "none" is remembered until it has one. */
    private suspend fun askServerForRegistryFile(): HomebaseFile? {
        val file = findFileHeaderByUid(SystemDriveConstants.chatDrive.alias, REGISTRY_UNIQUE_ID)
        if (file != null) {
            forgetServerHasNone()
        } else if (credentialsManager.getActiveCredentials() != null) {
            // An answer that arrives during a sign-out must not outlive its wipe.
            databaseManager.keyValue.upsertValue(SERVER_HAS_NONE_KEY, byteArrayOf(1))
        }
        return file
    }

    private suspend fun serverSaidItHasNone(): Boolean = databaseManager.keyValue.selectByKey(SERVER_HAS_NONE_KEY) != null

    private suspend fun forgetServerHasNone() {
        databaseManager.keyValue.deleteByKey(SERVER_HAS_NONE_KEY)
    }

    /**
     * The server half of [bootstrap], run after the fact for callers that took the
     * [bootstrap] `deferServerReconcile` fast path. Fetches the authoritative registry
     * and emits [onMount] for every drive the server lists that the current baseline
     * doesn't — a drive activated on ANOTHER device. Removals are deliberately not
     * emitted here, matching [bootstrap]'s union semantics; [reconcile] propagates those
     * once the local index catches up.
     *
     * A failed fetch is a no-op: the local set already in play stands, and the next
     * chat-drive sync delivering the registry file reconciles through [reconcile].
     *
     * [known] is the drive set the caller has already mounted. It is required because this
     * also runs on the headless path, where [start] has never been called and the observer
     * baseline is still empty — without it every already-mounted drive would be re-emitted.
     * Discovered drives are folded into that baseline too, so a [start] already running
     * doesn't re-emit them when the chat-drive sync later lands the same file.
     */
    suspend fun reconcileWithServer(known: Set<Uuid>, onMount: suspend (LabeledDrive) -> Unit) {
        val file = fetchServerRegistryFile().getOrNull() ?: return
        storeLocallyIfMissing(file)
        val server = parseDrivesInUse(file)
        val added = stateMutex.withLock {
            val fresh = server.filter { it.drive.alias !in known && it.drive.alias !in currentDriveIds }
            currentDriveIds = currentDriveIds + fresh.map { it.drive.alias }
            fresh
        }
        Logger.i(tag = TAG) {
            "reconcileWithServer: server has ${server.size} drive(s), ${added.size} new to this device"
        }
        for (drive in added) onMount(drive)
    }

    // Reconnects and the observer read the local index; without the row they see no drives at all.
    private suspend fun storeLocallyIfMissing(file: HomebaseFile) {
        if (loadWholeLocalRegistry() != null) return
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return
        try {
            MainIndexMetaHelpers.HomebaseFileProcessor(databaseManager).baseUpsertEntryZapZap(
                identityId = identityId,
                driveId = SystemDriveConstants.chatDrive.alias,
                fileHeader = file,
                cursor = null,
            )
            Logger.i(tag = TAG) { "registry file missing locally — stored the server copy" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "failed to store server registry file locally" }
        }
    }

    private fun unionByAlias(
        primary: List<LabeledDrive>,
        secondary: List<LabeledDrive>,
    ): List<LabeledDrive> {
        val seen = HashSet<Uuid>(primary.size + secondary.size)
        val result = ArrayList<LabeledDrive>(primary.size + secondary.size)
        for (drive in primary) if (seen.add(drive.drive.alias)) result.add(drive)
        for (drive in secondary) if (seen.add(drive.drive.alias)) result.add(drive)
        return result
    }

    /**
     * Register [drive] in the cross-device registry. Idempotent: if [drive] is already
     * in the list this is a no-op with no network I/O.
     *
     * Callers typically go through `AuthConnectionCoordinator.mountDrive(...)` rather
     * than invoking this directly.
     */
    suspend fun addDrive(drive: LabeledDrive) {
        updateRegistry { current ->
            if (current.any { it.drive.alias == drive.drive.alias }) current
            else current + drive
        }
    }

    /**
     * Register [drive] without letting the registry write decide whether the activation
     * happens. Three failures are contained, all of which mean "the server would not take the
     * write", never "the client is broken":
     *
     *  - a transport failure (offline, timeout, dropped socket),
     *  - a 403 on the Chat drive that holds the registry file — the app token's write grant was
     *    revoked or narrowed in the owner console, and
     *  - a 401 — the whole token is void, so this write was never going to land. Rethrowing
     *    here would only add a process death; ending the session is not this layer's call.
     *
     * In all three the drive stays out of the cross-device list until a later activation
     * re-registers it, and [AuthConnectionCoordinator.mountDrive] carries on to mount it
     * locally — which is the caller's actual goal and works off a read grant this write does not
     * gate. Rethrowing instead both aborted the local mount and, because every add-on
     * activates from a `viewModelScope.launch` with no CoroutineExceptionHandler, killed the
     * process. Every other failure still propagates.
     */
    suspend fun addDriveBestEffort(drive: LabeledDrive) {
        try {
            addDrive(drive)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val transport = e.isTransientNetworkFailure()
            val unauthorized = e.isUnauthorized()
            if (!transport && !unauthorized && !e.isRecoverablePermissionFailure()) throw e
            Logger.w(tag = TAG, throwable = e) {
                val reason = when {
                    transport -> "a transport failure"
                    unauthorized -> "a 401 — the token is void"
                    else -> "a 403 on the Chat drive"
                }
                "addDrive(${drive.label}) hit $reason — not registered this session"
            }
        }
    }

    /**
     * Deregister the drive identified by [driveId]. No-op if the drive wasn't in the
     * list, or if no registry file exists yet.
     */
    suspend fun removeDrive(driveId: Uuid) {
        updateRegistry { current ->
            current.filter { it.drive.alias != driveId }
        }
    }

    /**
     * Start observing cross-device registry changes. Callers are expected to have
     * already mounted the drives in [initialBaseline] at connect time — [start] uses
     * that set as the diff baseline WITHOUT re-emitting [onMount] for any of them.
     * Callbacks fire only for SUBSEQUENT changes.
     *
     * Defaults to `loadDrives()` for the cold-boot case (returning user, registry
     * already in local DB). On fresh login the caller should pass the result of
     * [bootstrap] explicitly, since the local DB may not contain the registry file
     * yet (it was fetched directly from the server).
     *
     * Safe to call repeatedly — the observer is cancelled and restarted.
     */
    suspend fun start(
        onMount: suspend (LabeledDrive) -> Unit,
        onUnmount: suspend (Uuid) -> Unit,
        initialBaseline: Set<Uuid>? = null,
    ) {
        stop()
        val baseline = initialBaseline
            ?: loadDrives().mapTo(HashSet()) { it.drive.alias }
        stateMutex.withLock {
            currentDriveIds = baseline
        }
        observerJob = scope.launch {
            eventBus.events.collect { event ->
                val chatDriveAlias = SystemDriveConstants.chatDrive.alias
                when (event) {
                    is BackendEvent.DataEvent.BatchReceived -> {
                        if (event.driveId != chatDriveAlias) return@collect
                        // Live WS-push event (DriveSync is silent). Match on the
                        // well-known uniqueId — stronger than matching on fileType
                        // alone. There is exactly one registry file per identity.
                        val touchesRegistry = event.batchData.any {
                            it.fileMetadata.appData.uniqueId == REGISTRY_UNIQUE_ID
                        }
                        if (!touchesRegistry) return@collect
                        reconcile(onMount, onUnmount)
                    }

                    is BackendEvent.DriveEvent.Stopped -> {
                        if (event.driveId != chatDriveAlias) return@collect
                        // Silent-DriveSync contract: DriveSync runs landed N files
                        // in DriveMainIndex without per-batch events; the registry
                        // file may be among them. Reconcile picks up any cross-
                        // device drive add/remove.
                        //
                        // Gate on totalCount > 0 ALONE (not on result == Success):
                        // DriveSync writes each batch before the next starts, so
                        // Stopped(Aborted, totalCount > 0) still means real rows
                        // landed — possibly including the registry file. Reconcile
                        // reads from DB and is idempotent against unchanged state,
                        // so a spurious call when the registry didn't change is a
                        // cheap no-op. totalCount == 0 means cursor at HEAD: no
                        // DB change, nothing to reconcile against.
                        if (event.totalCount > 0) {
                            reconcile(onMount, onUnmount)
                        }
                    }

                    else -> { /* Started / Progress / other events: no-op */ }
                }
            }
        }
    }

    suspend fun stop() {
        observerJob?.cancel()
        observerJob = null
        stateMutex.withLock {
            currentDriveIds = emptySet()
        }
    }

    private suspend fun reconcile(
        onMount: suspend (LabeledDrive) -> Unit,
        onUnmount: suspend (Uuid) -> Unit,
    ) {
        val fresh = loadLocalRegistry() ?: run {
            Logger.w(tag = TAG) { "reconcile: no local registry file — keeping mounted drives" }
            return
        }
        val freshDriveIds = fresh.mapTo(HashSet()) { it.drive.alias }
        val added: List<LabeledDrive>
        val removed: List<Uuid>
        stateMutex.withLock {
            added = fresh.filter { it.drive.alias !in currentDriveIds }
            removed = (currentDriveIds - freshDriveIds).toList()
            currentDriveIds = freshDriveIds
        }
        for (drive in added) onMount(drive)
        for (alias in removed) onUnmount(alias)
    }

    /**
     * Read-modify-write loop against the singleton registry file. [mutate] receives
     * the current list (possibly empty if no file exists yet) and returns the new
     * list. If [mutate] returns an identical list, the write is skipped.
     *
     * Retries on `ExistingFileWithUniqueId` (a race on the very first create — another
     * device beat us to it) and `VersionTagMismatch` (another device updated between
     * our read and our write). Other errors propagate immediately.
     */
    private suspend fun updateRegistry(mutate: (List<LabeledDrive>) -> List<LabeledDrive>) {
        val chatDriveId = SystemDriveConstants.chatDrive.alias
        // Before the write, not after: one the server stored but never answered must not leave "none" behind.
        forgetServerHasNone()
        repeat(MAX_CONFLICT_RETRIES) {
            val existing = getFileHeaderByUid(chatDriveId, REGISTRY_UNIQUE_ID)
            val currentList = existing?.let { parseRegistryContent(it) } ?: emptyList()
            val newList = mutate(currentList)
            if (newList == currentList) {
                Logger.d(tag = TAG) { "updateRegistry: no-op (list unchanged)" }
                return
            }
            try {
                if (existing == null) uploadNewRegistryFile(newList)
                else updateRegistryFile(existing, newList)
                Logger.i(tag = TAG) {
                    "updateRegistry: wrote ${newList.size} drive(s): ${newList.map { it.label }}"
                }
                return
            } catch (e: ClientException) {
                val retryable = e.errorCode == OdinClientErrorCode.ExistingFileWithUniqueId
                    || e.errorCode == OdinClientErrorCode.VersionTagMismatch
                if (!retryable) throw e
                Logger.i(tag = TAG) {
                    "updateRegistry: ${e.errorCode} — re-fetching and retrying"
                }
            }
        }
        throw IllegalStateException(
            "DriveRegistry: could not update registry after $MAX_CONFLICT_RETRIES retries"
        )
    }

    private suspend fun uploadNewRegistryFile(drives: List<LabeledDrive>) {
        val keyHeader = KeyHeader.newRandom16()
        val metadata = UploadFileMetadata(
            allowDistribution = false,
            isEncrypted = true,
            appData = UploadAppFileMetaData(
                uniqueId = REGISTRY_UNIQUE_ID,
                fileType = RegistryDriveFileType,
                content = OdinSystemSerializer.serialize(drives),
            ),
        )
        val request = UploadFileRequest(
            driveId = SystemDriveConstants.chatDrive.alias,
            keyHeader = keyHeader,
            metadata = metadata.encryptContent(keyHeader),
        )
        uploadFile(request)
    }

    private suspend fun updateRegistryFile(existing: HomebaseFile, drives: List<LabeledDrive>) {
        // Preserve the existing aesKey — rotating it would break encrypted payloads
        // (we have none, but this matches the convention from ConversationService.updateAdminFile).
        // Fresh IV per revision prevents IV reuse with the same key.
        val keyHeader = KeyHeader(
            iv = ByteArrayUtil.getRndByteArray(16),
            aesKey = existing.keyHeader.aesKey,
        )
        val metadata = UploadFileMetadata(
            allowDistribution = existing.serverMetadata.allowDistribution,
            isEncrypted = existing.serverFileIsEncrypted,
            versionTag = existing.fileMetadata.versionTag,
            appData = UploadAppFileMetaData(
                uniqueId = REGISTRY_UNIQUE_ID,
                fileType = RegistryDriveFileType,
                content = OdinSystemSerializer.serialize(drives),
            ),
        )
        val instructions = FileUpdateInstructionSet(
            transferIv = ByteArrayUtil.getRndByteArray(16),
            locale = UpdateLocale.Local,
            recipients = emptyList(),
            manifest = UpdateManifest.build(
                payloads = null,
                toDeletePayloads = null,
                thumbnails = null,
                generatePayloadIv = false,
            ),
        )
        val request = UpdateFileByUniqueIdRequest(
            driveId = SystemDriveConstants.chatDrive.alias,
            uniqueId = REGISTRY_UNIQUE_ID,
            keyHeader = keyHeader,
            instructions = instructions,
            metadata = metadata.encryptContent(keyHeader),
        )
        updateFileByUniqueId(request)
    }

    private fun parseDrivesInUse(file: HomebaseFile): List<LabeledDrive> = parseRegistryContent(file).inUse()

    private fun parseRegistryContent(file: HomebaseFile): List<LabeledDrive> = readRegistryContent(file) ?: emptyList()

    /** Null when the file has no content, or content that doesn't parse. */
    private fun readRegistryContent(file: HomebaseFile): List<LabeledDrive>? {
        val content = file.fileMetadata.appData.content ?: return null
        return try {
            OdinSystemSerializer.deserialize<List<LabeledDrive>>(content)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "corrupt content in registry file" }
            null
        }
    }

    companion object {
        private const val TAG = "DriveRegistry"
        private const val MAX_CONFLICT_RETRIES = 5
        private val SERVER_HAS_NONE_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0f01")
    }
}

/**
 * File type of the [DriveRegistry] singleton on the Chat drive. Combined with
 * [REGISTRY_UNIQUE_ID] there is exactly one such file per identity.
 */
const val RegistryDriveFileType: Int = 4242

/**
 * Well-known `uniqueId` of the singleton registry file on the Chat drive. Stable
 * across builds — two devices writing to the registry resolve to the same file and
 * conflict cleanly via versionTag. (This UUID previously keyed the per-device KV
 * blob; reused here for recognizability.)
 */
val REGISTRY_UNIQUE_ID: Uuid = Uuid.parse("00000000-0000-0000-0000-000000d71700")

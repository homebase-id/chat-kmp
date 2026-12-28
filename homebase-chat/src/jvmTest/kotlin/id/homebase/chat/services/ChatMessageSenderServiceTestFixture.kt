package id.homebase.chat.services
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.contacts.ContactKeys
import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.RecipientSeals
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.services.convo.ConversationParticipantLookup
import id.homebase.chat.services.convo.FakePayloadBundleEncryptor
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.chat.services.outbox.OptimisticWriterPort
import id.homebase.chat.testPayloadReader
import id.homebase.chat.viewonce.ownerCredentials
import id.homebase.core.avatars.ConversationAvatarModel
import id.homebase.upload.PayloadBundleEncryptor
import id.homebase.upload.PayloadCacheSeeder
import id.homebase.upload.UploadService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Fixture for [ChatMessageSenderService] focused on the static-shape contract
 * of `sendMessageInternal`'s outbox enqueue: the resulting `(uniqueId,
 * dependencyUniqueId)` row, given the caller's `previousMessageUniqueId` and
 * the in-memory per-conversation chain tracker the service maintains.
 *
 * Wiring choices:
 *   - Real in-memory SQLite DB + real [OutboxSync] with `setOnline(false)`,
 *     same pattern as [id.homebase.chat.services.convo.ConversationServiceTestFixture].
 *     Outbox rows are inspectable via [drainOutbox] / [drainOutboxInDependencyOrder].
 *   - Real [OptimisticWriter] (writes to the in-memory DB).
 *   - Fake [ConversationParticipantLookup] ([SeedableConversationLookup]) so
 *     tests can pre-register a conversation and its recipients without paying
 *     the cost of constructing a real [id.homebase.chat.services.convo.ConversationStream].
 *   - Fake [PayloadBundleEncryptor] returning empty bundles — the tests use
 *     plain text messages that fit in the file header (`buildMessageContentAndBundle`
 *     short-circuits before any payload work).
 *   - [FakeMessageLookup] for `chatMessageStream` — the new chain-related code path
 *     in `sendMessageInternal` does not call it, but the constructor requires
 *     a non-null instance.
 *   - Real [DriveFileProvider] backed by a [MockEngine] that returns 500 for
 *     every request. Construction requires it; the send path doesn't call it.
 *   - [NoopFileOperationsProvider] — only invoked for over-budget messages,
 *     and the tests stay under the budget so it's never reached.
 *
 * Use via `ChatMessageSenderServiceTestFixture().use { fixture -> ... }` so
 * the in-memory DB is closed at the end of each test.
 */
class ChatMessageSenderServiceTestFixture : AutoCloseable {

    val testIdentityId: Uuid = ChatMessageStreamTestFixture.testIdentityId
    val chatDriveId: Uuid = ChatMessageStreamTestFixture.chatDriveId
    val testDomain: String = ChatMessageStreamTestFixture.testDomain

    lateinit var dbm: DatabaseManager
        private set
    lateinit var credentialsManager: CredentialsManager
        private set
    lateinit var eventBus: EventBus
        private set
    lateinit var outboxSync: OutboxSync
        private set
    lateinit var conversationLookup: SeedableConversationLookup
        private set
    lateinit var payloadEncryptor: FakePayloadBundleEncryptor
        private set
    lateinit var optimisticWriter: OptimisticWriter
        private set

    /**
     * @param messageLookup override for tests that need `getMessage`/`getMessageFile`
     *   to return real data (e.g. the resend tests' DB-backed lookup).
     * @param engineHandler override for the [MockEngine] backing [DriveFileProvider] —
     *   the default 500s everything (send-path tests never reach it); resend tests
     *   script the by-uid server check with it.
     */
    suspend fun build(
        scope: CoroutineScope = TestScope(),
        encryptorOverride: PayloadBundleEncryptor? = null,
        messageLookup: ((DatabaseManager) -> MessageLookup)? = null,
        engineHandler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
            respondError(HttpStatusCode.InternalServerError)
        },
        fileOps: FileOperationsProvider = NoopFileOperationsProvider(),
        seals: RecipientSeals = noSeals,
    ): ChatMessageSenderService {
        dbm = createInMemoryDbm()
        credentialsManager = ownerCredentials()
        eventBus = EventBus()

        outboxSync = OutboxSync(
            databaseManager = dbm,
            uploader = ThrowingOutboxUploader,
            eventBus = eventBus,
            scope = scope,
        ).also { it.setOnline(false) }

        conversationLookup = SeedableConversationLookup(testDomain)
        payloadEncryptor = FakePayloadBundleEncryptor()

        optimisticWriter = OptimisticWriter(
            credentialsManager = credentialsManager,
            dbm = dbm,
            eventBus = eventBus,
            outboxSync = outboxSync,
        )

        return testChatMessageSenderService(
            scope = scope,
            outboxSync = outboxSync,
            optimisticWriter = optimisticWriter,
            credentialsManager = credentialsManager,
            conversations = conversationLookup,
            messageLookup = messageLookup?.invoke(dbm) ?: FakeMessageLookup(),
            dbm = dbm,
            encryptor = encryptorOverride ?: payloadEncryptor,
            httpClient = HttpClient(MockEngine { request -> engineHandler(request) }),
            fileOps = fileOps,
            seals = seals,
        )
    }

    /**
     * Register a conversation so [ChatMessageSenderService] sees a non-null
     * [ConversationUiModel] when it queries `conversationStream.getConversationById`.
     * Recipients are everything except [testDomain].
     */
    fun seedConversation(
        conversationId: Uuid = Uuid.random(),
        others: List<String>,
        isGroup: Boolean = others.size > 1,
    ): Uuid {
        conversationLookup.register(testConversation(conversationId, testDomain, others, isGroup))
        return conversationId
    }

    /**
     * Insert a synthetic outbox row with `uniqueId = conversationId` and no
     * dependency, simulating the conversation-file row that
     * `ConversationService.createConversation` would have enqueued. Tests use
     * this to verify "the message waits for the conversation row" without
     * standing up the full [ConversationService] graph.
     *
     * The row is inserted via the real [outboxSync.tryEnqueue] using a minimal
     * [DeleteFilesByGroupIdOutboxRequest] — type doesn't matter for the chain
     * test (the checkout SQL only cares about the uniqueId / dependencyUniqueId
     * pair), and this request doesn't require encryption or attached payloads.
     */
    suspend fun enqueuePendingConversationFileRow(conversationId: Uuid) {
        outboxSync.tryEnqueue(
            id.homebase.api.client.drives.files.DeleteFilesByGroupIdOutboxRequest(
                driveId = chatDriveId,
                groupIds = listOf(conversationId),
            ),
        )
    }

    suspend fun outboxRowCount(): Long = dbm.outbox.count()

    /**
     * Drain checked-out rows. Same caveat as the helper in
     * `ConversationServiceTestFixture`: rows whose `dependencyUniqueId` still
     * exists in the table won't surface — use [drainOutboxInDependencyOrder]
     * for chained enqueues.
     */
    suspend fun drainOutbox(): List<Outbox> {
        val drained = mutableListOf<Outbox>()
        while (true) {
            val row = dbm.outbox.checkout() ?: break
            drained += row
        }
        return drained
    }

    /**
     * Drain ALL rows by checkout-and-delete in a loop, surfacing rows in
     * dependency order (head first). Use to assert chain shape.
     */
    suspend fun drainOutboxInDependencyOrder(): List<Outbox> {
        val drained = mutableListOf<Outbox>()
        while (true) {
            val row = dbm.outbox.checkout() ?: break
            drained += row
            dbm.outbox.deleteByRowId(row.rowId)
        }
        return drained
    }

    override fun close() {
        if (::dbm.isInitialized) dbm.close()
    }

    // One in-memory connection serves every thread: reads on their own lane meet an open outbox checkout cursor (SQLITE_BUSY).
    private fun createInMemoryDbm(): DatabaseManager {
        val lane = Dispatchers.Default.limitedParallelism(1)
        return DatabaseManager({
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            OdinDatabase.Schema.create(driver)
            driver
        }, dispatcher = lane, readDispatcher = lane)
    }

}

// ---------- Test doubles (local to this fixture) ----------

class SeedableConversationLookup(private val testDomain: String) : ConversationParticipantLookup {
    private val conversations = mutableMapOf<Uuid, ConversationUiModel>()

    fun register(conversation: ConversationUiModel) {
        conversations[conversation.id] = conversation
    }

    override fun getConversationById(conversationId: Uuid): ConversationUiModel? =
        conversations[conversationId]

    override suspend fun getRecipients(
        conversationId: Uuid,
        additionalRecipients: List<OdinId>,
        recipientOverride: List<OdinId>?,
    ): List<OdinId> {
        val base = recipientOverride
            ?: conversations[conversationId]?.participants
            ?: return emptyList()
        return (base + additionalRecipients)
            .filter { it.domainName != testDomain }
            .distinct()
    }

    // lastRead dirty tracking — these chain-shape tests don't exercise the
    // writeback, but the interface requires them.
    override suspend fun advancedLastRead(
        conversationId: Uuid,
        candidate: kotlin.time.Instant,
    ) {
        val convo = conversations[conversationId] ?: return
        conversations[conversationId] = convo.advancedLastRead(candidate)
    }

    override suspend fun refreshUnreadCount(conversationId: Uuid) {}

    override fun getDirtyConversationIds(): List<Uuid> =
        conversations.values.filter { it.dirty || it.previewDue }.map { it.id }

    override fun setPreviewDue(conversationId: Uuid, isDue: Boolean) {
        conversations[conversationId] = (conversations[conversationId] ?: return).copy(previewDue = isDue)
    }

    override suspend fun clearLastReadDirtyIfUnchanged(
        conversationId: Uuid,
        pushed: id.homebase.api.common.time.UnixTimeUtc,
    ) {
        val convo = conversations[conversationId] ?: return
        conversations[conversationId] = convo.clearedDirtyIfUnchanged(pushed.milliseconds)
    }
}



internal fun testConversation(
    conversationId: Uuid,
    owner: String,
    others: List<String>,
    isGroup: Boolean = others.size > 1,
): ConversationUiModel = ConversationUiModel(
    id = conversationId,
    name = "test",
    latestMessageTimestamp = Instant.fromEpochMilliseconds(0),
    admins = setOf(OdinId(owner)),
    unreadCount = 0,
    avatarTiny = null,
    avatarInitials = "",
    participants = (listOf(owner) + others).map { OdinId(it) },
    lastRead = Instant.fromEpochMilliseconds(0),
    avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback),
    isGroup = isGroup,
    conversationState = ConversationState.Active,
)

/** Nobody has a key to seal to. */
val noSeals = RecipientSeals { to -> to.associateWith { PeerKey.NoDrive } }

/**
 * The app's send spine over a test's own outbox and optimistic writer: one [PayloadCacheSeeder]
 * shared by the service and its [UploadService], as in DI. [httpClient] backs [DriveFileProvider],
 * which the send path doesn't call.
 */
internal fun testChatMessageSenderService(
    scope: CoroutineScope,
    outboxSync: OutboxSync,
    optimisticWriter: OptimisticWriter,
    credentialsManager: CredentialsManager,
    conversations: ConversationParticipantLookup,
    messageLookup: MessageLookup,
    dbm: DatabaseManager,
    encryptor: PayloadBundleEncryptor = FakePayloadBundleEncryptor(),
    httpClient: HttpClient = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) }),
    fileOps: FileOperationsProvider = NoopFileOperationsProvider(),
    seals: RecipientSeals = noSeals,
): ChatMessageSenderService {
    val driveCache = DriveFileProviderCached(httpClient, credentialsManager, fileOps)
    val driveFileProvider = DriveFileProvider(httpClient, credentialsManager, driveCache)
    val payloadReader = testPayloadReader(httpClient, credentialsManager, driveCache, fileOps, own = driveFileProvider)
    val cacheSeeder = PayloadCacheSeeder(driveFileProvider, fileOps)
    return ChatMessageSenderService(
        outboxSync = outboxSync,
        conversationStream = conversations,
        payloadBundleEncryptionService = encryptor,
        scope = scope,
        chatMessageStream = messageLookup,
        optimisticWriter = optimisticWriter,
        fileOperationsProvider = fileOps,
        driveFileProvider = driveFileProvider,
        driveUploadProvider = DriveUploadProvider(httpClient, credentialsManager, fileOps),
        payloadReader = payloadReader,
        payloadCacheSeeder = cacheSeeder,
        uploadService = UploadService(
            encryptor = encryptor,
            outboxSync = outboxSync,
            optimisticWriter = OptimisticWriterPort(optimisticWriter),
            payloadCacheSeeder = cacheSeeder,
        ),
        payloadDownloadService = PayloadDownloadService(payloadReader, fileOps),
        contactKeys = ContactKeys(httpClient, credentialsManager, dbm),
        seals = seals,
        shareSuggestionDonor = ShareSuggestionDonor(),
    )
}

/** Real files under a temp dir, so a streamed export lands on disk as it does in the app; [close] deletes them. */
internal class DiskFileOperationsProvider : FileOperationsProvider, AutoCloseable {
    private val dir: String = java.nio.file.Files.createTempDirectory("hb-chat-fwd").toString()

    override fun close() {
        java.io.File(dir).deleteRecursively()
    }
    val inMemoryWrites = mutableListOf<String>()
    override fun getCacheDirectory() = dir
    override fun openFileInput(path: String) =
        io.ktor.client.request.forms.InputProvider(java.io.File(path).length()) { java.io.File(path).inputStream().asSource().buffered() }
    override suspend fun readFileBytes(path: String): ByteArray = java.io.File(path).readBytes()
    override fun deleteTempFile(path: String): Boolean = java.io.File(path).delete()
    override fun getFileSize(path: String): Long = java.io.File(path).length()
    override suspend fun writeBytesToTempFile(bytes: ByteArray, prefix: String, suffix: String): String {
        inMemoryWrites += prefix
        val f = java.io.File.createTempFile(prefix, suffix, java.io.File(dir))
        f.writeBytes(bytes)
        return f.path
    }
    override suspend fun writeBytesToShareOutboundFile(bytes: ByteArray, suffix: String): String = error("not used")
    override suspend fun writeStream(path: String, data: kotlinx.coroutines.flow.Flow<ByteArray>) {
        java.io.File(path).parentFile?.mkdirs()
        java.io.File(path).outputStream().buffered().use { out -> data.collect { out.write(it) } }
    }
}

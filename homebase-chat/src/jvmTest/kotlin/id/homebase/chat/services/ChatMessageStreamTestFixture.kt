@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.client.contacts.ContactsProvider
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.chat.data.MessageUiModel
import id.homebase.core.contacts.ConnectionCacheRepository
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.contacts.ContactService
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.chat.testPayloadReader
import id.homebase.chat.unwired
import id.homebase.chat.viewonce.VO_OWNER
import id.homebase.chat.viewonce.ownerCredentials
import id.homebase.core.config.chatTargetDrive
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** A real [ChatMessageStream] on an in-memory database, without DI. */
internal class ChatMessageStreamTestFixture private constructor(
    val dbm: DatabaseManager,
    val eventBus: EventBus,
    val credentialsManager: CredentialsManager,
    val outboxSync: OutboxSync,
    val optimisticWriter: OptimisticWriter,
    val stream: ChatMessageStream,
    private val background: Job,
) {
    var onSurfaced: (List<MessageUiModel>) -> Unit = {}

    /** Background work first: a read still running would find the database closed. */
    suspend fun close() {
        background.cancelAndJoin()
        dbm.close()
    }

    fun awaitPostSyncRefresh(): CompletableDeferred<Unit> =
        CompletableDeferred<Unit>().also { done ->
            stream.onPostSyncRefreshComplete = { done.complete(Unit) }
        }

    /** A sync that wrote [brought] files ends, and the loaded chats have caught up. */
    suspend fun syncEnds(brought: Int = 1) {
        val refreshed = awaitPostSyncRefresh()
        eventBus.emit(BackendEvent.DriveEvent.Stopped(chatDriveId, brought, BackendEvent.DriveResult.Completed))
        refreshed.await()
    }

    /** Build a chat-message header without writing it to `DriveMainIndex`. */
    fun buildMessageFile(
        userDateMs: Long,
        uniqueId: Uuid = Uuid.random(),
        text: String = "msg-${uniqueId.toString().take(8)}",
        author: String = testDomain,
        groupId: Uuid = conversationId,
    ): HomebaseFile {
        val content =
            """{"message":"$text","deliveryStatus":20,"isEdited":false,"version":1}"""
                .replace("\"", "\\\"")
        return OdinSystemSerializer.deserialize<HomebaseFile>(
            """{
                "fileId": "${Uuid.random()}",
                "driveId": "$chatDriveId",
                "fileState": "active",
                "fileSystemType": "standard",
                "serverFileIsEncrypted": false,
                "keyHeader": {
                    "iv": [0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0],
                    "aesKey": {"bytes": [0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]}
                },
                "fileMetadata": {
                    "globalTransitId": "${Uuid.random()}",
                    "created": $userDateMs,
                    "updated": $userDateMs,
                    "transitCreated": $userDateMs,
                    "transitUpdated": 0,
                    "isEncrypted": false,
                    "senderOdinId": "$author",
                    "originalAuthor": "$author",
                    "appData": {
                        "uniqueId": "$uniqueId",
                        "tags": null,
                        "fileType": ${ChatProtocol.MessageFileType},
                        "dataType": 0,
                        "groupId": "$groupId",
                        "userDate": $userDateMs,
                        "content": "$content",
                        "previewThumbnail": null,
                        "archivalStatus": 0
                    },
                    "localAppData": null,
                    "referencedFile": null,
                    "reactionPreview": null,
                    "versionTag": "${Uuid.random()}",
                    "payloads": [],
                    "dataSource": null
                },
                "serverMetadata": {
                    "accessControlList": {
                        "requiredSecurityGroup": "owner",
                        "circleIdList": null,
                        "odinIdList": null
                    },
                    "doNotIndex": false,
                    "allowDistribution": true,
                    "fileSystemType": "standard",
                    "fileByteCount": 100,
                    "originalRecipientCount": 0,
                    "transferHistory": null
                },
                "priority": 300,
                "fileByteCount": 100
            }"""
        )
    }

    /** The chat as the screen has it, kept for the whole test: collected anew, it would read all of it anew. */
    val screen: StateFlow<ChatMessagesData> by lazy {
        stream.observeMessages(conversationId).also { screen -> CoroutineScope(Dispatchers.Default + background).launch { screen.collect { } } }
    }

    /** What the screen has once it caught up with the window and the database, or still has after 5 s. */
    suspend fun onScreen(): ChatMessagesData.Messages = withContext(Dispatchers.Default) {
        val startsAt = dbm.chatReadCount.selectFirstActiveMessageSentAt(testIdentityId, chatDriveId, conversationId) ?: Long.MAX_VALUE
        val caughtUp = ChatMessagesData.Messages(stream.window(conversationId) ?: MessageWindow(), UnixTimeUtc(startsAt).toInstant())
        withTimeoutOrNull(5_000) { screen.first { it == caughtUp } }
        screen.value as ChatMessagesData.Messages
    }

    /** As our server leaves it: without its unique id, so it goes by its file id from then on. */
    fun deleted(file: HomebaseFile): HomebaseFile = file.copy(
        fileState = FileState.Deleted,
        fileMetadata = file.fileMetadata.copy(
            updated = file.fileMetadata.updated.addMilliseconds(1),
            appData = file.fileMetadata.appData.copy(uniqueId = null, content = ""),
            localAppData = null,
        ),
    )

    suspend fun commit(file: HomebaseFile) {
        val record = MainIndexMetaHelpers.HomebaseFileProcessor(dbm)
            .convertFileHeaderToDriveMainIndexRecord(testIdentityId, chatDriveId, file)
        MainIndexMetaHelpers.upsertDriveMainIndex(dbm, record)
    }

    suspend fun seedMessage(userDateMs: Long): Uuid {
        val file = buildMessageFile(userDateMs)
        commit(file)
        return file.uniqueId()
    }

    companion object {
        val testIdentityId: Uuid = Uuid.parse("7b1be23b-48bb-4304-bc7b-db5910c09a92")
        val chatDriveId: Uuid = chatTargetDrive.alias
        const val testDomain: String = VO_OWNER
        val conversationId: Uuid = Uuid.parse("11111111-1111-1111-1111-111111111111")

        suspend fun build(
            scope: TestScope,
            // The DB lanes and the stream's mapping on one dispatcher keep a test in virtual time.
            dispatcher: CoroutineDispatcher? = null,
            // Its network calls fail without one.
            httpClient: HttpClient = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) }),
            pinMessage: suspend (messageId: Uuid) -> Unit = {},
            uploader: OutboxUploader = ThrowingOutboxUploader,
            // One that a stream before it used already, for a restart.
            inner: JdbcSqliteDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) },
            wrapDriver: (SqlDriver) -> SqlDriver = { it },
        ): ChatMessageStreamTestFixture {
            val driver = wrapDriver(inner)
            val dbm = if (dispatcher == null) {
                DatabaseManager({ driver })
            } else {
                DatabaseManager({ driver }, dispatcher = dispatcher, readDispatcher = dispatcher)
            }
            val credentialsManager = ownerCredentials()
            val eventBus = EventBus()
            val outboxSync = OutboxSync(
                databaseManager = dbm,
                uploader = uploader,
                eventBus = eventBus,
                scope = scope.backgroundScope,
            ).also { it.setOnline(false) }
            val optimisticWriter = OptimisticWriter(
                credentialsManager = credentialsManager,
                dbm = dbm,
                eventBus = eventBus,
                outboxSync = outboxSync,
            )
            lateinit var fixture: ChatMessageStreamTestFixture
            val stream = testChatMessageStream(
                dbm, credentialsManager, eventBus, optimisticWriter, scope.backgroundScope, dispatcher ?: Dispatchers.Default,
                httpClient = httpClient,
                pinMessage = pinMessage,
                surfacedListeners = listOf(SurfacedListener { fixture.onSurfaced(it) }),
            )
            fixture = ChatMessageStreamTestFixture(
                dbm, eventBus, credentialsManager, outboxSync, optimisticWriter, stream, scope.backgroundScope.coroutineContext.job,
            )
            return fixture
        }
    }
}

internal fun HomebaseFile.uniqueId(): Uuid = fileMetadata.appData.uniqueId!!

/** Its constructor isn't visible here; all the screens ask is who is signed in. */
internal fun testOwnerSessionRepository(session: OwnerSession?): OwnerSessionRepository = unwired<OwnerSessionRepository>().also {
    OwnerSessionRepository::class.java.getDeclaredField("user").apply { isAccessible = true }.set(it, MutableStateFlow(session))
}

/** A real [ContactService] without DI; its network calls fail unless [httpClient] answers them. */
internal fun testContactService(
    dbm: DatabaseManager,
    credentialsManager: CredentialsManager,
    eventBus: EventBus,
    scope: CoroutineScope,
    httpClient: HttpClient = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) }),
) = ContactService(
    contactRepository = ContactRepository(
        contactsProvider = ContactsProvider(httpClient, credentialsManager) { _, _ -> null },
        contactPayloadReader = { _, _, _ -> null },
        databaseManager = dbm,
        credentialsManager = credentialsManager,
        eventBus = eventBus,
        scope = scope,
    ),
    connections = ConnectionService(
        provider = ConnectionNetworkProvider(httpClient, credentialsManager),
        appOf = { null },
        isOnline = { true },
        eventBus = eventBus,
        scope = scope,
        cache = ConnectionCacheRepository(dbm, credentialsManager),
    ),
    scope = scope,
)

/** A real [ChatMessageStream] without DI; its network calls fail unless [httpClient] answers them. */
internal fun testChatMessageStream(
    dbm: DatabaseManager,
    credentialsManager: CredentialsManager,
    eventBus: EventBus,
    optimisticWriter: OptimisticWriter,
    scope: CoroutineScope,
    mapDispatcher: CoroutineDispatcher = Dispatchers.Default,
    httpClient: HttpClient = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) }),
    onOlderStatusMessages: suspend (Uuid) -> Unit = {},
    pinMessage: suspend (messageId: Uuid) -> Unit = {},
    surfacedListeners: List<SurfacedListener> = emptyList(),
): ChatMessageStream {
    val driveCache = DriveFileProviderCached(httpClient, credentialsManager, NoopFileOperationsProvider())
    val drives = DriveFileProvider(httpClient, credentialsManager, driveCache)
    return ChatMessageStream(
        credentialsManager = credentialsManager,
        contactService = testContactService(dbm, credentialsManager, eventBus, scope, httpClient),
        ownerDisplayName = { null },
        dbm = dbm,
        eventBus = eventBus,
        scope = scope,
        driveFileProvider = drives,
        payloadReader = testPayloadReader(httpClient, credentialsManager, driveCache, NoopFileOperationsProvider(), own = drives),
        optimisticWriter = optimisticWriter,
        serverHistory = ChatServerHistory(
            credentialsManager = credentialsManager,
            dbm = dbm,
            driveQueryProvider = DriveQueryProvider(httpClient, credentialsManager),
            onStatusMessages = onOlderStatusMessages,
        ),
        mapDispatcher = mapDispatcher,
        pinMessage = { messageId, _ -> pinMessage(messageId) },
        surfacedListeners = surfacedListeners,
    )
}

internal object ThrowingOutboxUploader : OutboxUploader {
    override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
        error("OutboxUploader.upload should never be called while the test outbox is offline")
    }
}

/**
 * The window's copy of [messageId] once [settled] holds for it (null when the window lost it). The stream applies events
 * in its own scope, which advanceUntilIdle doesn't wait for, so this waits on the window itself, up to 5 s; on a
 * timeout it returns the window's current copy for the caller's assertion to report.
 */
internal suspend fun ChatMessageStream.awaitMessage(
    conversationId: Uuid,
    messageId: Uuid,
    settled: (MessageUiModel?) -> Boolean,
): MessageUiModel? {
    fun ChatMessagesData.message() = (this as? ChatMessagesData.Messages)?.window?.messages?.firstOrNull { it.id == messageId }
    val matched = withContext(Dispatchers.Default) {
        withTimeoutOrNull(5_000) { observeMessages(conversationId).first { it is ChatMessagesData.Messages && settled(it.message()) } }
    }
    return if (matched != null) matched.message() else messageInWindow(conversationId, messageId)
}

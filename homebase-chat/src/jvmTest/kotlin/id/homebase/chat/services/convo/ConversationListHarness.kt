package id.homebase.chat.services.convo

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.FirstLoad
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.testContactService
import id.homebase.chat.services.testOwnerSessionRepository
import id.homebase.chat.unwired
import id.homebase.core.contacts.ContactService
import id.homebase.core.feed.FeedPreferences
import id.homebase.core.filesync.FilesyncPreferences
import id.homebase.core.share.ShareConversationCacheWriter
import id.homebase.core.sync.OptionalDriveActivation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

/** The real list and the real service on [ConversationServiceTestFixture], with a real database; a test says what [firstLoad] is. */
internal class ConversationListHarness(
    val fixture: ConversationServiceTestFixture,
    val stream: ConversationStream,
    val service: ConversationService,
    val firstLoad: MutableStateFlow<FirstLoad>,
    val contacts: ContactService,
    val scope: CoroutineScope,
) {
    /** Heard live, as the socket's worker tells it, which has saved it by then. */
    suspend fun arrives(file: HomebaseFile) {
        fixture.insertHomebaseFile(file)
        hears(file)
    }

    suspend fun hears(vararg files: HomebaseFile) =
        fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, files.toList()))

    suspend fun awaitList(settled: (ConversationsData) -> Boolean) = withTimeout(5_000) { stream.conversations.first(settled) }

    suspend fun stopped(result: BackendEvent.DriveResult, files: Int = 0) =
        fixture.eventBus.emit(BackendEvent.DriveEvent.Stopped(fixture.chatDriveId, files, result))

    /** Only hearing it live gives a row this message, and events are taken in one after the other: once the row has it, what came before is done. */
    suspend fun everythingBeforeIsTakenIn(conversationId: Uuid, from: OdinId, sentAt: Long = System.currentTimeMillis() + 60_000) {
        arrives(text(conversationId, from, sentAt))
        awaitList { data -> data.row(conversationId)?.lastMessage?.text == "hello" }
    }

    /** Holds the database's one lane meanwhile: what needs it waits, what doesn't goes on. */
    suspend fun whileTheDatabaseIsBusy(meanwhile: suspend () -> Unit) {
        val busy = CountDownLatch(1)
        val free = CountDownLatch(1)
        val holder = scope.launch {
            fixture.dbm.withWriteTransaction {
                busy.countDown()
                free.await()
            }
        }
        withContext(Dispatchers.IO) { busy.await() }
        try {
            meanwhile()
        } finally {
            free.countDown()
        }
        holder.join()
    }

    /** All that came before, in a chat of its own. */
    suspend fun takesInWhatCame() {
        val other = Uuid.random()
        arrives(conversationFile(other, System.currentTimeMillis()))
        everythingBeforeIsTakenIn(other, OdinId("alice.test"))
    }

    fun text(conversationId: Uuid, from: OdinId, sentAt: Long) = textMessage(conversationId, "hello", sentAt, from)

    fun textMessage(conversationId: Uuid, text: String, sentAt: Long, from: OdinId, pending: Boolean = false) = file(
        Uuid.random(), ChatProtocol.MessageFileType, content = """{"message":"$text"}""", sender = from, updated = sentAt,
        groupId = conversationId, userDate = sentAt, versionTag = Uuid.random().takeUnless { pending },
        localTags = if (pending) listOf(ChatProtocol.isPendingSendTag) else emptyList(),
    )

    /** The chat's file as our server has it once [archivalStatus] is on it, [at] a time or just after the last change. */
    suspend fun fileWith(conversationId: Uuid, archivalStatus: ArchivalStatus, at: Long? = null): HomebaseFile = fixture.getConversationFile(conversationId)!!.let {
        it.copy(fileMetadata = it.fileMetadata.copy(
            updated = at?.let(::UnixTimeUtc) ?: it.fileMetadata.updated.addMilliseconds(10),
            appData = it.fileMetadata.appData.copy(archivalStatus = archivalStatus),
        ))
    }

    fun spin(ns: Long) {
        val until = System.nanoTime() + ns
        while (System.nanoTime() < until) Thread.onSpinWait()
    }
}

internal fun conversationList(
    owner: OdinId,
    lastReadDebounceMs: Long = Long.MAX_VALUE / 2,
    previewDebounceMs: Long = lastReadDebounceMs,
    firstLoad: FirstLoad = FirstLoad.NotOne,
    test: suspend ConversationListHarness.() -> Unit,
) = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val fixture = ConversationServiceTestFixture(owner.domainName)
    try {
        val state = MutableStateFlow(firstLoad)
        lateinit var stream: ConversationStream
        lateinit var contacts: ContactService
        val service = fixture.build(scope = scope, lastReadDebounceMs = lastReadDebounceMs, previewDebounceMs = previewDebounceMs, stream = {
            contacts = testContactService(fixture.dbm, fixture.credentialsManager, fixture.eventBus, scope)
            // Never started, and hears nothing: no drive is mounted.
            val drives = DriveSyncManager(unwired(), fixture.credentialsManager, EventBus(), scope, fixture.dbm, mandatoryDrives = emptyMap())
            val activation = OptionalDriveActivation(drives, unwired(), unwired())
            stream = ConversationStream(
                credentialsManager = fixture.credentialsManager,
                contactService = contacts,
                ownerSessionRepository = testOwnerSessionRepository(session = null),
                dbm = fixture.dbm,
                eventBus = fixture.eventBus,
                scope = scope,
                shareCacheWriter = ShareConversationCacheWriter(unwired(), activation, FilesyncPreferences(fixture.dbm), FeedPreferences(fixture.dbm)),
                imageLoader = unwired(),
                cacheStorage = unwired(),
                optimisticWriter = fixture.optimisticWriter,
                optionalDriveActivation = activation,
                groupChanges = fixture.groupChanges,
                firstLoad = state,
            )
            stream
        })
        try {
            ConversationListHarness(fixture, stream, service, state, contacts, scope).test()
        } finally {
            // Before the database closes under what still runs: that would fail whichever test comes next.
            scope.coroutineContext.job.cancelAndJoin()
        }
    } finally {
        scope.cancel()
        fixture.close()
    }
}

/** In a long list, [meanwhile] happens to one chat after another, each at another point of a [refresh]; each has to end [right] and stay so. */
internal fun whileTheListIsRefreshed(
    before: suspend ConversationListHarness.(Uuid) -> Unit = {},
    refresh: suspend ConversationListHarness.(Uuid) -> Unit = { stream.runInitialLoad(atStart = false) },
    meanwhile: suspend ConversationListHarness.(Uuid) -> Unit,
    right: (ConversationUiModel?) -> Boolean,
) = conversationList(OdinId("owner.test")) {
    val rounds = 100
    val (toMeasure, chats) = List(rounds + 10) { Uuid.random() }.let { it.take(10) to it.drop(10) }
    repeat(400) { fixture.insertHomebaseFile(conversationFile(Uuid.random(), System.currentTimeMillis())) }
    (toMeasure + chats).forEach { before(it) }
    stream.runInitialLoad(atStart = false)
    val longestNs = toMeasure.map {
        val startedAt = System.nanoTime()
        refresh(it)
        System.nanoTime() - startedAt
    }.drop(5).max()
    val wrong = mutableSetOf<Uuid>()
    chats.forEachIndexed { i, id ->
        val refreshing = scope.async { refresh(id) }
        spin(longestNs * i / rounds)
        meanwhile(id)
        refreshing.await()
        takesInWhatCame()
        chats.take(i + 1).filterNotTo(wrong) { right(stream.getConversationById(it)) }
    }
    assertEquals(0, wrong.size, "of $rounds chats")
}

package id.homebase.chat.messageinfo

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.files.reactions.GetGroupReactionsResponse
import id.homebase.api.client.drives.files.reactions.GroupReactionItem
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.websockets.InternalDriveFileId
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageStreamTestFixture
import id.homebase.chat.services.ChatMessageStreamTestFixture.Companion.chatDriveId
import id.homebase.chat.services.ChatMessageStreamTestFixture.Companion.testDomain
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.FakeConversationParticipantLookup
import id.homebase.chat.services.FakeLocalLastReadUpdater
import id.homebase.chat.services.NoopFileOperationsProvider
import id.homebase.chat.services.convo.FakeConversationLoader
import id.homebase.chat.services.testContactService
import id.homebase.chat.services.testOwnerSessionRepository
import id.homebase.chat.unwired
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** An open Message info keeps up with its message and the outbox, on a real stream, outbox and database. */
class MessageInfoFollowsOutboxTest {

    private class ScriptedUploader : OutboxUploader {
        /** By message: each attempt waits for its answer, null for sent. */
        val answers = mutableMapOf<Uuid, CompletableDeferred<Exception?>>()

        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            answers.getOrPut(outboxRecord.uniqueId) { CompletableDeferred() }.await()?.let { throw it }
        }
    }

    private class Open(
        val test: TestScope, val app: ChatMessageStreamTestFixture, val uploader: ScriptedUploader, val historyReads: List<String>,
        val reactions: MutableList<GroupReactionItem>, val messageId: Uuid, val screen: ViewModelStore, val viewModel: MessageInfoViewModel,
    ) {
        val state get() = viewModel.uiState.value

        suspend fun connect() {
            app.outboxSync.setOnline(true)
            app.outboxSync.send()
            test.runCurrent()
        }

        fun answer(id: Uuid, failure: Exception? = null) {
            uploader.answers.remove(id)!!.complete(failure)
            test.runCurrent()
        }

        fun tryNow() {
            viewModel.onUiAction(MessageInfoUiAction.TryNowClicked)
            test.runCurrent()
        }
    }

    /** Message info opened on a message waiting offline, behind [earlier] when there is one. */
    private fun waiting(earlier: Uuid? = null, check: suspend Open.() -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val uploader = ScriptedUploader()
        val historyReads = mutableListOf<String>()
        val reactions = mutableListOf<GroupReactionItem>()
        val http = HttpClient(MockEngine) {
            engine {
                this.dispatcher = dispatcher
                addHandler {
                    if (it.url.encodedPath.endsWith("transfer-history")) historyReads += it.url.encodedPath
                    if (it.url.encodedPath.endsWith("group-reactions")) {
                        respond(OdinSystemSerializer.serialize(GetGroupReactionsResponse(reactions.toList())))
                    } else {
                        respondError(HttpStatusCode.InternalServerError)
                    }
                }
            }
        }
        val app = ChatMessageStreamTestFixture.build(this, dispatcher, uploader = uploader)
        val screen = ViewModelStore()
        try {
            val messageId = app.seedMessage(1_000)
            app.optimisticWriter.updateLocalTags(chatDriveId, messageId, listOf(ChatProtocol.isPendingSendTag))
            earlier?.let { app.enqueue(it) }
            app.enqueue(messageId, behind = earlier)
            val credentials = app.credentialsManager
            val viewModel = MessageInfoViewModel(
                savedStateHandle = SavedStateHandle(
                    mapOf("conversationId" to Uuid.random().toString(), "messageId" to messageId.toString(), "fileId" to Uuid.random().toString()),
                ),
                chatMessageStream = app.stream,
                ownerSessionRepository = testOwnerSessionRepository(OwnerSession(OdinId(testDomain), null, null, null, null, null, null, null)),
                driveFileProvider = DriveFileProvider(http, credentials, DriveFileProviderCached(http, credentials, NoopFileOperationsProvider())),
                contactService = testContactService(app.dbm, credentials, app.eventBus, backgroundScope),
                chatMessageActionService = ChatMessageActionService(
                    unwired(), FakeConversationParticipantLookup(), FakeConversationLoader(), FakeLocalLastReadUpdater(), app.stream,
                    DriveFileGroupReactionProvider(http, credentials), credentials, unwired(), unwired(),
                    app.dbm, app.outboxSync, app.optimisticWriter,
                ),
                chatMessageSenderService = unwired(),
                outboxSync = app.outboxSync,
            )
            screen.put("info", viewModel)
            runCurrent()
            Open(this, app, uploader, historyReads, reactions, messageId, screen, viewModel).check()
        } finally {
            screen.clear()
            app.close()
            Dispatchers.resetMain()
        }
    }

    private suspend fun ChatMessageStreamTestFixture.enqueue(id: Uuid, behind: Uuid? = null) =
        outboxSync.tryEnqueue(chatDriveId, id, behind, priority = 0, uploadType = DriveOutboxUploader.UploadNewFile, json = "{}")

    @Test
    fun backOnlineItSendsAndTheScreenSaysSo() = waiting {
        assertEquals(OutgoingSendState.Queued, state.sendState)
        assertTrue(state.outboxIsOffline && state.message!!.isPendingSend)

        connect()
        assertFalse(state.outboxIsOffline)
        assertTrue(state.isActivelyUploading)

        answer(messageId)
        assertEquals(OutgoingSendState.Sent, state.sendState)
        assertFalse(state.message!!.isPendingSend)
        assertNull(state.outboxRow)
    }

    @Test
    fun theConnectionAloneIsFollowedWhenNothingIsDue() = waiting {
        app.outboxSync.setOnline(true)
        test.runCurrent()
        assertFalse(state.outboxIsOffline)

        app.outboxSync.setOnline(false)
        test.runCurrent()
        assertTrue(state.outboxIsOffline)
    }

    @Test
    fun eachFailedAttemptShowsItsOwnReasonAndCountdown() = waiting {
        connect()
        answer(messageId, IllegalStateException("first"))
        assertEquals(OutgoingSendState.Queued, state.sendState)
        assertEquals(2, state.attemptNumber)
        assertTrue("first" in state.failureDetails!!)
        val firstDue = assertNotNull(state.nextAttemptAtMs)

        tryNow()
        assertTrue(state.isActivelyUploading)
        assertFalse(state.canTryNow)
        answer(messageId, IllegalStateException("second"))
        assertEquals(3, state.attemptNumber)
        assertTrue("second" in state.failureDetails!!)
        assertTrue(state.nextAttemptAtMs!! > firstDue)
        assertTrue(state.canTryNow)

        tryNow()
        answer(messageId)
        assertEquals(OutgoingSendState.Sent, state.sendState)
    }

    @Test
    fun tryNowStaysAwayWhileItIsHandled() = waiting {
        connect()
        answer(messageId, IllegalStateException("first"))
        val uploading = Uuid.random()
        app.enqueue(uploading)
        app.outboxSync.send()
        test.runCurrent()

        tryNow() // Waits for the running upload.
        val next = Uuid.random()
        app.enqueue(next)
        test.runCurrent()
        assertFalse(state.canTryNow)

        answer(uploading)
        answer(next)
        test.advanceTimeBy(1.seconds)
        test.runCurrent()
        assertFalse(state.isTryingNow)
        assertTrue(state.isActivelyUploading)
    }

    @Test
    fun aMessageTheOutboxGivesUpOnTurnsFailedWithARetry() = waiting {
        app.dbm.outbox.apply { repeat(19) { checkInFailed(checkout()!!.checkOutStamp!!, 0L) } }
        connect()
        answer(messageId, IllegalStateException("last"))
        assertEquals(OutgoingSendState.Failed, state.sendState)
        assertTrue(state.message!!.isFailedSend && state.canRetry)
    }

    @Test
    fun onceTheEarlierMessageIsSentItSaysItsOwnState() {
        val earlier = Uuid.random()
        waiting(earlier) {
            assertTrue(state.waitingOnEarlierMessage)
            connect()
            assertTrue(state.waitingOnEarlierMessage && state.isActivelyUploading)

            answer(earlier)
            assertFalse(state.waitingOnEarlierMessage)
            assertTrue(state.isActivelyUploading)

            answer(messageId)
            assertEquals(OutgoingSendState.Sent, state.sendState)
        }
    }

    @Test
    fun theServersCopyArrivingBeforeTheUploadEndsLeavesNoLeftoverRowBehind() = waiting {
        connect()
        val sent = app.buildMessageFile(userDateMs = 9_000, uniqueId = messageId)
            // The server leaves the author off my own messages.
            .let { it.copy(fileMetadata = it.fileMetadata.copy(originalAuthor = null)) }
        app.commit(sent)
        app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(chatDriveId, listOf(sent)))
        test.runCurrent()

        assertEquals(OutgoingSendState.Sent, state.sendState)
        assertFalse(state.hasLingeringOutboxRow)
        assertEquals(sent.fileId, state.message!!.fileId)
        assertTrue(sent.fileId.toString() in historyReads.last(), "the recipients are read for the file the server has")
    }

    @Test
    fun aReactionThatArrivesMeanwhileIsListed() = waiting {
        assertTrue(state.reactions.isEmpty())
        val reacted = app.buildMessageFile(userDateMs = 9_000, uniqueId = messageId)
        app.commit(reacted)
        reactions += GroupReactionItem("""{"emoji":"X"}""", OdinId("bob.test"), InternalDriveFileId(chatDriveId, reacted.fileId), 0)
        app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(chatDriveId, listOf(reacted)))
        test.runCurrent()

        assertEquals("bob.test" to "X", state.reactions.single().let { it.odinId to it.emoji })
    }

    @Test
    fun aClosedScreenStopsFollowing() = waiting {
        val whenClosed = state
        screen.clear()
        connect()
        answer(messageId)
        assertEquals(whenClosed, state)
    }
}

package id.homebase.chat.conversationlist

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NetworkException
import id.homebase.api.common.OdinId
import id.homebase.api.file.SourceUnavailableException
import id.homebase.api.image.SendQuality
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowInfoMessage
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.MomentShareOutcome
import id.homebase.chat.moments.MomentSharePart
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.widget.testPhoto
import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.chat_error_attachment_unavailable
import id.homebase.resources.chat_error_moment_share
import id.homebase.resources.chat_error_moment_share_partial
import id.homebase.resources.chat_moment_already
import id.homebase.resources.error_unreachable
import kotlinx.io.IOException
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentSharePlaceholderTest {

    private val conversation = Uuid.random()
    private val photo = AttachmentPendingFile.FileImage(id = Uuid.random(), file = testPhoto())
    private val editor = FullScreenOverlay.AttachmentData(photo.attachmentId, "Family", conversation, listOf(photo))
    private val action = ConversationListUiAction.ShareMoment(conversation, "Temple at dawn", listOf(photo), SendQuality.Standard)
    private val shareId = Uuid.random()
    private val placeholder = PendingOutgoingMessage(
        id = shareId,
        conversationId = conversation,
        text = action.description,
        attachmentCount = 1,
        sentAt = Instant.fromEpochMilliseconds(0),
        isMoment = true,
    )

    private fun started() = MutableStateFlow(MessageListUiState(fullScreenOverlay = editor)).apply {
        update { it.startingOwnSend(placeholder) }
    }

    private fun MessageListUiState.showsPlaceholder() = pendingOutgoing.any { it.id == shareId && it.isMoment }

    private fun row(id: Uuid): MessageListContentModel.Message {
        val me = OdinId("me.test")
        val now = Instant.fromEpochMilliseconds(1_700_000_000_000L)
        return MessageListContentModel.Message(
            MessageUiModel(
                id = id, globalTransitId = null, fileId = Uuid.random(),
                conversationId = conversation, content = "", userDate = now, modified = null,
                created = now, originalAuthor = me, sender = me, displayName = me.domainName,
                localReadTimestamp = null, isDeleted = false, isPendingSend = true,
                versionTag = Uuid.NIL, messageAppData = MessageAppData(), reactionPreview = null,
                previewThumbnail = null, payloads = null, keyHeader = KeyHeader.empty(), hasMore = false,
            ),
        )
    }

    @Test
    fun sharing_closesItsEditorAndShowsTheMomentPlaceholder_atOnce() {
        val state = started().value
        assertNull(state.fullScreenOverlay)
        assertTrue(state.showsPlaceholder())
        assertEquals(UploadStatus.Preparing, state.uploadProgress[shareId])
        assertEquals(shareId, state.scrollToLatestRequest)
    }

    @Test
    fun theEditorIsClosed_whileTheShareIsStillPrepared_andTheRowTakesOver() = runTest {
        val state = started()
        val prepared = CompletableDeferred<Unit>()
        val share = async {
            state.underMomentPlaceholder(shareId, onScreen = { true }) { sendShare, _ ->
                sendShare { prepared.await() }
                MomentShareOutcome.Shared
            }
        }
        runCurrent()
        assertNull(state.value.fullScreenOverlay)
        assertTrue(state.value.showsPlaceholder())

        prepared.complete(Unit)
        runCurrent()
        assertTrue(state.value.showsPlaceholder(), "the placeholder stays until the share's row is in the list")
        state.update { it.copy(messages = persistentListOf(row(shareId))) }
        assertEquals(MomentShareOutcome.Shared, share.await())
        assertFalse(state.value.showsPlaceholder())
        assertEquals(UploadStatus.Preparing, state.value.uploadProgress[shareId], "the row keeps the upload's progress")
    }

    @Test
    fun inAnotherChat_theShareDoesntWaitForItsRow() = runTest {
        val state = started()
        var shared = false
        state.underMomentPlaceholder(shareId, onScreen = { false }) { sendShare, _ ->
            sendShare { }
            shared = true
        }
        assertTrue(shared)
        assertEquals(0L, testScheduler.currentTime, "no handoff wait")
        assertFalse(state.value.showsPlaceholder())
        assertEquals(UploadStatus.Preparing, state.value.uploadProgress[shareId])
    }

    @Test
    fun aShareThatFailsWhilePrepared_leavesTheChat_andSaysWhy() = runTest {
        val state = started()
        val outcome = state.underMomentPlaceholder(shareId, onScreen = { true }) { sendShare, _ ->
            try {
                sendShare { error("The video couldn't be compressed") }
                MomentShareOutcome.Shared
            } catch (e: IllegalStateException) {
                MomentShareOutcome.Failed(e)
            }
        }
        assertFalse(state.value.showsPlaceholder())
        assertNull(state.value.uploadProgress[shareId])
        assertEquals(ShowErrorMessage(MR.string.chat_error_moment_share, reason = FailureReason.Quoted("The video couldn't be compressed")), outcome.event())
    }

    @Test
    fun aFailureBeforeTheShare_removesThePlaceholderToo() = runTest {
        val state = started()
        runCatching { state.underMomentPlaceholder<MomentShareOutcome>(shareId, onScreen = { true }) { _, _ -> error("no thumbnail") } }
        assertFalse(state.value.showsPlaceholder())
        assertNull(state.value.uploadProgress[shareId])
    }

    @Test
    fun onlyMarks_removeThePlaceholder_andAlreadyAMomentIsStillSaid() = runTest {
        val state = started()
        val outcome = state.underMomentPlaceholder(shareId, onScreen = { true }) { _, nothingToShare ->
            nothingToShare()
            assertFalse(state.value.showsPlaceholder(), "gone before the marks run")
            MomentShareOutcome.AlreadyMoment
        }
        assertFalse(state.value.showsPlaceholder())
        assertEquals(ShowInfoMessage(MR.string.chat_moment_already), outcome.event())
    }

    @Test
    fun eachFailure_saysWhy() {
        assertEquals(
            ShowErrorMessage(MR.string.chat_error_attachment_unavailable),
            MomentShareOutcome.Failed(SourceUnavailableException("/gone.jpg")).event(),
        )
        assertEquals(
            ShowErrorMessage(MR.string.chat_error_moment_share_partial, reason = FailureReason.Known(MR.string.error_unreachable)),
            MomentShareOutcome.Partial(MomentSharePart.Share, NetworkException(IOException("A TLS error caused the secure connection to fail")), listOf(0), captionSent = true).event(),
        )
        assertNull(MomentShareOutcome.Shared.event())
    }
}

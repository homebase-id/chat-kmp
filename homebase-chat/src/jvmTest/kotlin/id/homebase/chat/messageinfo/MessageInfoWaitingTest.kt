package id.homebase.chat.messageinfo

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.MomentDescriptor
import id.homebase.chat.services.ChatDeliveryStatus
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.widget.OfflineAvatarKoin
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.msg_storage_full
import id.homebase.resources.msg_waiting_unreachable
import kotlinx.collections.immutable.persistentListOf
import org.koin.compose.KoinIsolatedContext
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class MessageInfoWaitingTest {
    private val outDir = File("../build/polish-shots").apply { mkdirs() }

    private val message = MessageUiModel(
        id = Uuid.random(), globalTransitId = null, fileId = Uuid.random(), conversationId = Uuid.random(),
        content = "Second breakfast?", userDate = Instant.fromEpochMilliseconds(0), modified = null,
        created = Instant.fromEpochMilliseconds(0), originalAuthor = OdinId("frodo.demo.rocks"),
        sender = OdinId("frodo.demo.rocks"), displayName = "Frodo", messageAppData = MessageAppData(),
        reactionPreview = null, previewThumbnail = null, payloads = persistentListOf(),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        versionTag = Uuid.NIL, isPendingSend = true, hasMore = false,
    )

    private fun queued() = MessageInfoUiState(
        isLoading = false, message = message, isOwnMessage = true, sendState = OutgoingSendState.Queued,
        ownerSession = OwnerSession(OdinId("frodo.demo.rocks"), "Frodo", "Frodo", "", null, null, null, null),
        waitingReason = FailureReason.Known(MR.string.msg_waiting_unreachable), failureDetails = "NetworkException: no route",
        attemptNumber = 1, canTryNow = true, nextAttemptAtMs = UnixTimeUtc.now().milliseconds + 100_000,
        isTransferHistoryLoading = true, isReactionsLoading = true,
    )

    private fun sent() = queued().copy(
        message = message.copy(isPendingSend = false), sendState = OutgoingSendState.Sent,
        waitingReason = null, failureDetails = null, attemptNumber = null, canTryNow = false, nextAttemptAtMs = null,
    )

    private fun show(state: MessageInfoUiState, name: String? = null, fontScale: Float = 1f, check: ComposeUiTest.() -> Unit = {}) {
        for (dark in listOf(false, true)) runDesktopComposeUiTest(411, 860) {
            // The spinner never lets the screen go idle.
            mainClock.autoAdvance = false
            setContent {
                KoinIsolatedContext(OfflineAvatarKoin) {
                    HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                        CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                            MessageInfoUi(uiState = state, onUiAction = { actions += it })
                        }
                    }
                }
            }
            mainClock.advanceTimeBy(600)
            check()
            if (name != null) {
                val image = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
                ImageIO.write(image, "png", File(outDir, "message-info-$name-${if (dark) "dark" else "light"}.png"))
            }
        }
    }

    private val actions = mutableListOf<MessageInfoUiAction>()

    private fun ComposeUiTest.assertSpinners(count: Int) =
        onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertCountEquals(count)

    @Test
    fun aQueuedMessageSaysWhyAndWhenItTriesAgainWithOneSpinner() = show(queued(), "queued") {
        onNodeWithText("Waiting to send").assertIsDisplayed()
        onNodeWithText("Couldn't reach your Homebase.").assertIsDisplayed()
        onNodeWithText("Trying again in 1:", substring = true).assertIsDisplayed()
        onNodeWithText("Attempt", substring = true).assertDoesNotExist()
        onNodeWithText("Copy details").assertIsDisplayed()
        onNodeWithText("NetworkException", substring = true).assertDoesNotExist()
        assertSpinners(1)
        actions.clear()
        onNodeWithText("Try now").performClick()
        assertEquals<List<MessageInfoUiAction>>(listOf(MessageInfoUiAction.TryNowClicked), actions)
    }

    @Test
    fun aMomentSentWhileTheScreenIsOpenKeepsItsBubble() {
        val sentMoment = message.copy(
            isPendingSend = false, versionTag = Uuid.random(), messageAppData = MessageAppData(deliveryStatus = ChatDeliveryStatus.Sent.value),
        )
        for ((descriptor, title) in listOf(
            MomentDescriptor.shared("", emptyMap()) to "You shared a moment",
            MomentDescriptor(target = Uuid.random()) to "Marked as a moment",
            MomentDescriptor.retracting(Uuid.random(), null) to "Removed from moments",
        )) {
            show(sent().copy(message = sentMoment.copy(messageContent = MessageContent.Moment(descriptor)))) {
                onNodeWithText(title).assertIsDisplayed()
            }
        }
    }

    @Test
    fun aServerRefusalIsQuotedAndSeveralAttemptsAreCounted() = show(
        queued().copy(waitingReason = FailureReason.Quoted("The folder is full. ".repeat(20).trim()), attemptNumber = 4), "refused",
    ) {
        onNodeWithText("Couldn't send: The folder is full.", substring = true).assertHeightIsAtMostTwoLines()
        onNodeWithText("Attempt 4 of 20").assertIsDisplayed()
        assertSpinners(1)
    }

    @Test
    fun aFullStorageKeepsItsMessage() = show(queued().copy(waitingReason = FailureReason.Known(MR.string.msg_storage_full)), "storage-full") {
        onNodeWithText("Not sent: your Homebase storage is full. It sends once you free up space.").assertIsDisplayed()
        assertSpinners(1)
    }

    @Test
    fun largeTextNeverCutsTheAppsOwnReason() =
        show(queued().copy(waitingReason = FailureReason.Known(MR.string.msg_storage_full)), "large-text", fontScale = 2f) {
            val lines = mutableListOf<TextLayoutResult>()
            onNodeWithText("Not sent: your Homebase storage", substring = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
            assertTrue(lines.single().lineCount > 2 && !lines.single().hasVisualOverflow)
        }

    @Test
    fun aFailedRowDueRightNowSaysItTriesAgainShortly() {
        show(queued().copy(nextAttemptAtMs = null)) { onNodeWithText("Trying again shortly.").assertIsDisplayed() }
        show(queued().copy(nextAttemptAtMs = null, waitingReason = null)) {
            onNodeWithText("Trying again", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun offlineWaitsForTheConnectionWithoutACountdown() = show(queued().copy(outboxIsOffline = true), "offline") {
        onNodeWithText("Waiting for connection").assertIsDisplayed()
        onNodeWithText("Trying again", substring = true).assertDoesNotExist()
        assertSpinners(1)
    }

    @Test
    fun waitingForAnEarlierMessageSaysSo() = show(queued().copy(waitingOnEarlierMessage = true), "earlier") {
        onNodeWithText("Waiting for an earlier message to send first").assertIsDisplayed()
        onNodeWithText("Couldn't reach your Homebase.").assertIsDisplayed()
        assertSpinners(1)
    }

    @Test
    fun aCheckedOutRowSaysItIsStuckOnce() {
        val stuck = "Stuck — the upload didn't finish and is still checked out"
        show(queued().copy(isCheckedOut = true, nextAttemptAtMs = null), "checked-out") {
            onAllNodesWithText(stuck).assertCountEquals(1)
            assertSpinners(1)
        }
        show(queued().copy(isCheckedOut = true, nextAttemptAtMs = null, waitingOnEarlierMessage = true)) {
            onAllNodesWithText(stuck).assertCountEquals(1)
        }
    }

    @Test
    fun anUploadUnderWayDoesNotRepeatTheLastFailure() =
        show(queued().copy(isCheckedOut = true, isActivelyUploading = true, nextAttemptAtMs = null, canTryNow = false), "uploading") {
            onNodeWithText("Sending…").assertIsDisplayed()
            onNodeWithText("Couldn't reach your Homebase.").assertDoesNotExist()
            assertSpinners(1)
        }

    @Test
    fun aSentMessageWithALeftoverRowSaysWhyAndOffersTryNow() = show(
        queued().copy(message = message.copy(isPendingSend = false), sendState = OutgoingSendState.Sent, hasLingeringOutboxRow = true), "leftover",
    ) {
        onNodeWithText("A pending outbox entry is still present for this message").assertIsDisplayed()
        onNodeWithText("Couldn't reach your Homebase.").assertIsDisplayed()
        onNodeWithText("Try now").assertIsDisplayed()
        assertSpinners(1)
    }

    @Test
    fun aSentMessageLoadsItsRecipientsAndReactionsWithOneSpinner() {
        show(sent(), "sent-loading") {
            onNodeWithText("Loading recipients and reactions…").assertIsDisplayed()
            assertSpinners(1)
        }
        show(sent().copy(isTransferHistoryLoading = false, isReactionsLoading = false), "sent") {
            onNodeWithText("Sent:", substring = true).assertIsDisplayed()
            onNodeWithText("Copy details").assertDoesNotExist()
            assertSpinners(0)
        }
    }

    @Test
    fun theBubblesIconSaysWhatTheStatusSays() {
        show(queued()) {
            onNodeWithContentDescription("Sending").assertIsDisplayed()
            onNodeWithContentDescription("Sent").assertDoesNotExist()
        }
        // The second one's tag still says pending, but the server was found to have it.
        for (state in listOf(sent(), sent().copy(message = message))) show(state) {
            onNodeWithContentDescription("Sent").assertIsDisplayed()
            onNodeWithContentDescription("Sending").assertDoesNotExist()
        }
        val failed = message.copy(
            isPendingSend = false, isFailedSend = true, messageAppData = MessageAppData(deliveryStatus = ChatDeliveryStatus.Failed.value),
        )
        show(sent().copy(message = failed, sendState = OutgoingSendState.Failed)) {
            onNodeWithContentDescription("Failed to send").assertIsDisplayed()
        }
    }

    @Test
    fun aMomentTheServerAlreadyHasKeepsItsBubble() {
        val moment = message.copy(messageContent = MessageContent.Moment(MomentDescriptor(target = Uuid.random())))
        show(sent().copy(message = moment)) {
            onNodeWithContentDescription("Sent").assertIsDisplayed()
            onNodeWithText("update", substring = true).assertDoesNotExist()
        }
    }

    private fun SemanticsNodeInteraction.assertHeightIsAtMostTwoLines() =
        assertTrue(getUnclippedBoundsInRoot().height <= 36.dp, "${getUnclippedBoundsInRoot().height}")
}

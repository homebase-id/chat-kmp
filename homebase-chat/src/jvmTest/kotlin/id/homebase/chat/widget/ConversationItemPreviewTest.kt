package id.homebase.chat.widget

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.ConversationUiModel.Companion.updateWithLatestMessage
import id.homebase.chat.data.LastMessageKind
import id.homebase.chat.data.LastMessagePreview
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.data.chatMessage
import id.homebase.chat.data.conversation
import id.homebase.chat.poll.PollDescriptor
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.chat.services.convo.OneOnOneConnectionStatus
import id.homebase.chat.viewonce.ViewOnceDescriptor
import id.homebase.chat.viewonce.ViewOnceIcon
import id.homebase.core.ui.theme.HomebaseTheme
import org.koin.compose.KoinIsolatedContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The row's preview line, drawn the same from a message on this device and from the conversation file. */
@OptIn(ExperimentalTestApi::class)
class ConversationItemPreviewTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")

    private fun ComposeUiTest.show(conversation: ConversationUiModel, status: OneOnOneConnectionStatus? = null, isMine: Boolean = false) = setContent {
        KoinIsolatedContext(OfflineAvatarKoin) {
            HomebaseTheme(darkTheme = false) {
                ConversationItem(
                    enrichedData = EnrichedConversationUiModel(
                        conversation, participants = emptyList(), missingConnections = emptyList(),
                        oneOnOneConnectionStatus = status, lastMessageIsMine = isMine,
                    ),
                    onClick = {}, onArchiveClick = {}, onContactClick = {}, isSelected = false,
                )
            }
        }
    }

    private fun labelOf(conversation: ConversationUiModel): ContentLabel? {
        var label: ContentLabel? = null
        runComposeUiTest {
            setContent { label = conversation.rowLabel() }
            waitForIdle()
        }
        return label
    }

    private fun payload(contentType: String, content: String? = null) =
        PayloadDescriptor(key = "chat_web0", contentType = contentType, descriptorContent = content)

    @Test
    fun aRowReadsTheSameFromTheMessageAndFromTheFile() {
        val memo = DescriptorContent.descriptorContentFromAudioFile("voice.m4a", 42)
        listOf<Pair<String, MessageUiModel>>(
            "hello there" to chatMessage(alice, 5, "**hello** there"),
            "This message was deleted" to chatMessage(alice, 5, "Deleted File", isDeleted = true),
            "Image" to chatMessage(alice, 5, payloads = listOf(payload("image/jpeg"))),
            "a caption" to chatMessage(alice, 5, "a caption", payloads = listOf(payload("image/jpeg"))),
            "Voice message · 00:42" to chatMessage(alice, 5, payloads = listOf(payload("audio/mp4", memo))),
            "my_tax_2026.pdf" to chatMessage(alice, 5, payloads = listOf(payload("application/pdf", "my_tax_2026.pdf"))),
            "Where to?" to chatMessage(alice, 5, messageContent = MessageContent.Poll(PollDescriptor("Where to?", listOf("a", "b")))),
            "Photo" to chatMessage(alice, 5, messageContent = MessageContent.ViewOnce(ViewOnceDescriptor("image", caption = "x")), payloads = listOf(payload("image/jpeg"))),
        ).forEach { (expected, message) ->
            val live = conversation().updateWithLatestMessage(message, me)
            val fromFile = conversation(stored = live.lastMessage, latestMs = 5)
            val label = assertNotNull(labelOf(live), expected)
            assertEquals(expected, label.text)
            assertEquals(label, labelOf(fromFile), expected)
        }
    }

    @Test
    fun aFileAlwaysShowsItsIconAndAPhotosCaptionStandsAlone() {
        fun label(kind: LastMessageKind) = labelOf(conversation(stored = LastMessagePreview(UnixTimeUtc(5), alice, kind.word, "words")))
        assertNotNull(label(LastMessageKind.File)?.icon)
        assertNotNull(label(LastMessageKind.Location)?.icon)
        assertEquals(ContentLabel("words", icon = null), label(LastMessageKind.Image))
    }

    @Test
    fun aViewOnceMessageFromTheFileReadsAsNotOpened() {
        val row = conversation(stored = LastMessagePreview(UnixTimeUtc(5), alice, LastMessageKind.ViewOnceVideo.word))
        assertEquals(ContentLabel("Video", ViewOnceIcon), labelOf(row))
    }

    @Test
    fun whatIsNotStoredStillShowsWhereTheMessageIs() {
        val unknown = conversation().updateWithLatestMessage(chatMessage(alice, 5, "Unknown message", MessageContent.Unknown(999)), me)
        assertEquals(typedMessageContentLabel(MessageContent.Unknown(999)), labelOf(unknown))
        val media = conversation().updateWithLatestMessage(chatMessage(alice, 5, "Media", MessageContent.ViewOnce(null), isDeleted = true), me)
        assertEquals("Media", labelOf(media)?.text)
    }

    @Test
    fun noMessagesYetIsOnlyForAChatKnownToBeEmpty() = runComposeUiTest {
        show(conversation())
        onAllNodes(hasTestTag("no_messages_text"), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun aMissingPreviewIsATimeAndNoText() = runComposeUiTest {
        show(conversation(latestMs = 5, hasHadMessages = true, participants = listOf(me, alice)), OneOnOneConnectionStatus.NotConnected(alice))
        onAllNodes(hasTestTag("no_messages_text"), useUnmergedTree = true).assertCountEquals(0)
        // The badge says it, the preview line doesn't.
        onAllNodesWithText("Not connected", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun ourOwnLastMessageFromTheFileSaysYou() = runComposeUiTest {
        show(conversation(stored = LastMessagePreview(UnixTimeUtc(5), me, "text", "see * you * there"), latestMs = 5), isMine = true)
        onNodeWithText("You:").assertExists()
        onNodeWithText("see * you * there").assertExists()
    }
}

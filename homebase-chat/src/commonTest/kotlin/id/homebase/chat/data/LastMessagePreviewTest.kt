package id.homebase.chat.data

import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.agentui.AgentUiDescriptor
import id.homebase.chat.calling.CallEventDescriptor
import id.homebase.chat.calling.CallOutcome
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.dice.ChainRoll
import id.homebase.chat.dice.DiceRollDescriptor
import id.homebase.chat.event.EventDescriptor
import id.homebase.chat.fileshare.FileShareDescriptor
import id.homebase.chat.groodle.GroodleDescriptor
import id.homebase.chat.poll.PollDescriptor
import id.homebase.chat.profilecard.ProfileCardDescriptor
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.builder.LocationPreviewDescriptor
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.ConversationLocalAppDataJson
import id.homebase.chat.viewonce.ViewOnceDescriptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** What a message becomes in the conversation file, and what a file's own reads as. */
class LastMessagePreviewTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")

    private fun previewOf(message: MessageUiModel) = message.asLastMessage(UnixTimeUtc(5), me).preview

    private fun textOf(content: String) = previewOf(chatMessage(alice, content = content))?.text

    private fun payload(contentType: String, key: String = "chat_web0", content: String? = null) =
        PayloadDescriptor(key = key, contentType = contentType, descriptorContent = content)

    private fun assertPreview(kind: String, text: String?, message: MessageUiModel, seconds: Int? = null) =
        assertEquals(LastMessagePreview(UnixTimeUtc(5), alice, kind, text, seconds), previewOf(message), "$kind $text")

    @Test
    fun eachKindOfMessageKeepsItsKindAndTitle() {
        val slot = 1_000L
        listOf(
            Triple(MessageContent.Poll(PollDescriptor("Where to?", listOf("a", "b"))), "poll", "Where to?"),
            Triple(MessageContent.Event(EventDescriptor(title = "Dinner", startUtcMs = slot, timezone = "UTC")), "event", "Dinner"),
            Triple(MessageContent.DiceRoll(DiceRollDescriptor(6, listOf(ChainRoll(Uuid.random(), alice, listOf(2, 3), rolledAtUtcMs = 1)))), "dice", "Rolled 5 (2d6)"),
            Triple(MessageContent.Groodle(GroodleDescriptor(title = "Hike", timezone = "UTC", slots = emptyList())), "groodle", "Hike"),
            Triple(MessageContent.CallEvent(CallEventDescriptor(CallOutcome.Completed, video = true)), "call", "Video call"),
            Triple(MessageContent.ContactCard(ContactCardDescriptor("Sam Gamgee")), "contact", "Sam Gamgee"),
            Triple(MessageContent.ProfileCard(ProfileCardDescriptor()), "profile", null),
            Triple(MessageContent.FileShare(FileShareDescriptor(circleId = "", title = "notes_v_2.txt", files = 1, bytes = 1, access = "view")), "fileShare", "notes_v_2.txt"),
            Triple(MessageContent.AgentUi(AgentUiDescriptor(fallback = "f", title = "Order")), "agent", "Order"),
            Triple(MessageContent.Location(location(caption = "Here", address = "Main St 5")), "location", "Here"),
            Triple(MessageContent.Location(location(caption = null, address = "Main St 5")), "location", "Main St 5"),
            Triple(MessageContent.Location(location(caption = null, address = "")), "location", null),
            Triple(MessageContent.Poll(descriptor = null), "poll", null),
        ).forEach { (content, kind, title) ->
            assertPreview(kind, title, chatMessage(alice, content = content.displayLabel, messageContent = content))
        }
    }

    private fun location(caption: String?, address: String) = LocationPreviewDescriptor(
        lat = 1.0, lon = 2.0, address = address, hasImage = false, imageWidth = null, imageHeight = null, caption = caption,
    )

    @Test
    fun attachmentsKeepTheirKindAndCaption() {
        val memo = DescriptorContent.descriptorContentFromAudioFile("voice.m4a", 42)
        listOf(
            "image" to listOf(payload("image/jpeg")),
            "gif" to listOf(payload("image/gif")),
            "video" to listOf(payload("video/mp4")),
            "link" to listOf(payload("image/png", key = ChatProtocol.PAYLOAD_KEY_LINKS)),
            "location" to listOf(payload("image/png", key = ChatProtocol.PAYLOAD_KEY_LOCATION)),
            "multipleMedia" to listOf(payload("image/jpeg"), payload("video/mp4", key = "chat_web1")),
        ).forEach { (kind, payloads) ->
            assertPreview(kind, null, chatMessage(alice, payloads = payloads))
            assertPreview(kind, "look here", chatMessage(alice, content = "**look** here", payloads = payloads))
        }
        assertPreview("audio", null, chatMessage(alice, payloads = listOf(payload("audio/mp4", content = memo))), seconds = 42)
        assertPreview("audio", null, chatMessage(alice, payloads = listOf(payload("audio/mpeg"))))
        val file = payload("application/pdf", content = "my_tax_2026.pdf")
        assertPreview("file", "my_tax_2026.pdf", chatMessage(alice, payloads = listOf(file)))
        assertPreview("file", "for you", chatMessage(alice, content = "for you", payloads = listOf(file)))
    }

    @Test
    fun theRestOfALongTextIsNoAttachment() {
        val rest = payload("application/json", key = ChatProtocol.DefaultPayloadKey)
        assertPreview("text", "a long text", chatMessage(alice, content = "a long text", payloads = listOf(rest)))
        assertPreview("image", "a long text", chatMessage(alice, content = "a long text", payloads = listOf(rest, payload("image/jpeg"))))
    }

    @Test
    fun aViewOnceMessageKeepsNeitherTextNorName() {
        val photo = MessageContent.ViewOnce(ViewOnceDescriptor(kind = "image", caption = "secret"))
        val video = MessageContent.ViewOnce(ViewOnceDescriptor(kind = "video", caption = "secret"))
        val named = listOf(payload("image/jpeg", content = "secret.jpg"))
        assertPreview("viewOncePhoto", null, chatMessage(alice, content = "secret", messageContent = photo, payloads = named))
        assertPreview("viewOnceVideo", null, chatMessage(alice, content = "secret", messageContent = video, payloads = named))
        // Spent: it stays what it was, not deleted.
        assertPreview("viewOncePhoto", null, chatMessage(alice, content = "Deleted File", messageContent = photo, isDeleted = true))
    }

    @Test
    fun aDeletedMessageKeepsNoText() {
        assertPreview("deleted", null, chatMessage(alice, content = "Deleted File", isDeleted = true, payloads = listOf(payload("image/jpeg", content = "a.jpg"))))
    }

    @Test
    fun whatHasNoKindIsNotStoredButStaysOnTheMessage() {
        val unknown = MessageContent.Unknown(dataType = 999)
        val lostItsKind = MessageContent.ViewOnce(null)
        listOf(unknown, lostItsKind).forEach {
            val here = chatMessage(alice, content = it.displayLabel, messageContent = it).asLastMessage(UnixTimeUtc(5), me)
            assertNull(here.preview)
            assertEquals(it, here.unstoredContent)
            assertEquals(alice, here.from)
        }
    }

    @Test
    fun ourOwnMessageIsFromUsEvenWithoutAnAuthor() {
        val here = chatMessage(author = null, content = "hi").asLastMessage(UnixTimeUtc(5), me)
        assertEquals(me, here.preview?.from)
        assertTrue(here.isMine)
    }

    @Test
    fun onlyWhatOurServerHasAndThisAppCouldReadIsConfirmed() {
        fun confirmed(message: MessageUiModel) = message.asLastMessage(UnixTimeUtc(5), me).isConfirmed
        assertTrue(confirmed(chatMessage(me)))
        assertFalse(confirmed(chatMessage(me, isPendingSend = true, isOnServer = false)))
        assertFalse(confirmed(chatMessage(me, isPendingSend = true)), "an edit on its way")
        assertFalse(confirmed(chatMessage(me, isFailedSend = true)))
        assertFalse(confirmed(chatMessage(alice, content = "Failed to parse", isUnreadable = true)))
    }

    @Test
    fun textLosesItsMarkdownFirstAndIsCutThen() {
        val forty = "1234567890123456789012345678901234567890"
        assertEquals("bold and more", textOf("**bold** and _more_"))
        assertEquals("a $forty".take(40), textOf("a **$forty**"), "the closing marks are past the cut")
        assertEquals("$forty".take(39), textOf("${forty.take(39)} **bold**"), "no space left at the end")
        assertEquals("bold", textOf("**bold"), "never closed")
        assertEquals("see the site now", textOf("see [the site](https://example.com/a/very/long/path/that/is/not/shown) now"))
        assertEquals("hi @frodo.demo.rocks!", textOf("hi @frodo.demo.rocks!"))
        assertEquals("above below", textOf("above\n<br>\nbelow"))
        assertEquals("one two", textOf("one\ntwo"))
        assertEquals("Shopping milk eggs", textOf("# Shopping\n- milk\n- eggs"))
        assertNull(textOf(""))
        assertNull(textOf("   \n "))
        assertNull(textOf("\n<br>\n"))
    }

    @Test
    fun everyTextIsCutAtAWholeCharacter() {
        val start = "a".repeat(39)
        val family = "👨‍👩‍👧"
        val title = start + family + "tail"
        val expected = start + family
        assertEquals(expected, textOf(title))
        assertEquals(expected, previewOf(chatMessage(alice, messageContent = MessageContent.Event(EventDescriptor(title = title, startUtcMs = 1, timezone = "UTC"))))?.text)
        assertEquals(expected, previewOf(chatMessage(alice, payloads = listOf(payload("application/pdf", content = title))))?.text)
        assertEquals(expected, previewOf(chatMessage(alice, content = title, payloads = listOf(payload("image/jpeg"))))?.text)
        assertEquals(start, textOf("$start\uD83D"), "half an emoji in the message")
    }

    @Test
    fun charactersPiledHighWithMarksDoNotFillTheConversationFile() {
        val pile = "e" + "́".repeat(500)
        assertEquals("hello $pile".length, textOf("hello $pile $pile")?.length)
        assertNull(textOf("e" + "́".repeat(5_000)))
    }

    private fun read(json: String) = OdinSystemSerializer.deserialize<ConversationLocalAppDataJson>(json)

    @Test
    fun aKindFromANewerAppReadsAsNoPreviewAndIsWrittenBackAsItWas() {
        val data = read("""{"lastReadTime":7,"draft":"hey","lastMessagePreview":{"at":5,"from":"alice.test","kind":"hologram","text":"x","depth":3}}""")
        assertEquals(7, data.lastReadTime?.milliseconds)
        assertEquals("hey", data.draft)
        assertNull(assertNotNull(data.lastMessagePreview).knownKind)
        assertEquals("hologram", read(OdinSystemSerializer.serialize(data)).lastMessagePreview?.kind)

        val row = conversation(stored = data.lastMessagePreview, latestMs = 5, hasHadMessages = true)
        assertNull(row.lastMessage)
        assertFalse(row.isKnownEmpty)
    }

    @Test
    fun aPreviewWithoutAKindOrFromAnOlderAppIsNone() {
        assertNull(assertNotNull(read("""{"lastMessagePreview":{"at":5}}""").lastMessagePreview).knownKind)
        assertNull(read("""{"lastReadTime":7}""").lastMessagePreview)
    }

    @Test
    fun whatIsStoredHasNoFieldForWhatOnlyTheMessageKnows() {
        val json = OdinSystemSerializer.serialize(textPreview("hi", atMs = 5, from = alice))
        assertEquals("""{"at":5,"from":"alice.test","kind":"text","text":"hi"}""", json)
    }

    @Test
    fun theStoredWordsNeverChange() {
        assertEquals(
            listOf(
                "text", "multipleMedia", "link", "location", "sticker", "gif", "image", "video", "audio", "file", "poll", "event",
                "dice", "groodle", "call", "contact", "profile", "fileShare", "agent", "viewOncePhoto", "viewOnceVideo", "deleted",
            ),
            LastMessageKind.entries.map { it.word },
        )
    }
}

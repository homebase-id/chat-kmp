package id.homebase.chat.data

import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.applyIncomingMessageBump
import id.homebase.chat.services.convo.mergeConversationFileUpdate
import id.homebase.chat.services.convo.mergeReloadedConversationRow
import id.homebase.chat.services.convo.withLastActiveMessage
import id.homebase.chat.data.ConversationUiModel.Companion.updateWithLatestMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Which last message a row shows, which one its file is to have, and what marks the conversation for that write. */
class LastMessageRulesTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")

    private fun ConversationUiModel.hears(message: MessageUiModel): ConversationUiModel =
        applyIncomingMessageBump(listOf(this), id, message, message.sqlUserDate, me)?.single() ?: this

    private fun ConversationUiModel.reads(ms: Long) = advancedLastRead(Instant.fromEpochMilliseconds(ms))

    private fun ConversationUiModel.toStore() = previewToStore(storedPreview)

    private fun stored(text: String, atMs: Long, from: OdinId = alice) = textPreview(text, atMs, from)

    // region what shows

    @Test
    fun theLaterOfTheFileAndThisDeviceShows() {
        val chat = conversation(stored = stored("from the file", 5), latestMs = 5)
        assertEquals("from the file", chat.lastMessage?.text)
        assertEquals("newer", chat.hears(chatMessage(alice, 6, "newer")).lastMessage?.text)
        assertEquals("from the message", chat.hears(chatMessage(alice, 5, "from the message")).lastMessage?.text)
    }

    @Test
    fun anOlderMessageLoadedDoesNotReplaceTheFilesNewerOne() {
        val chat = conversation(stored = stored("newest", 5), latestMs = 5).hears(chatMessage(alice, 3, "old, edited", isEdited = true))
        assertEquals("newest", chat.lastMessage?.text)
        assertNull(chat.lastMessageHere, "its ticks belong to the older one")
        assertFalse(chat.dirty)
        assertEquals("newest", chat.reads(5).toStore()?.text)
        assertEquals("newest", conversation(stored = stored("newest", 5)).updateWithLatestMessage(chatMessage(alice, 3, "old"), me).lastMessage?.text)
    }

    @Test
    fun withNoneInTheFileAnOlderMessageThanTheRowsTimeStillShows() {
        val chat = conversation(latestMs = 9).hears(chatMessage(alice, 3, "real one"))
        assertEquals("real one", chat.lastMessage?.text)
        assertEquals(9, chat.latestMessageTimestamp.toEpochMilliseconds())
        assertEquals(0, chat.unreadCount)
    }

    @Test
    fun aMissingPreviewIsNotAnEmptyChat() {
        assertTrue(conversation().isKnownEmpty)
        val unread = conversation(latestMs = 5, hasHadMessages = true)
        assertNull(unread.lastMessage)
        assertFalse(unread.isKnownEmpty)
        assertFalse(conversation().hears(chatMessage(alice, 3, "hi")).isKnownEmpty)
    }

    // endregion
    // region what marks, and what is written

    @Test
    fun anUnreadMessageDoesNotMark() {
        val chat = conversation(stored = stored("read", 3), lastReadMs = 3, latestMs = 3).hears(chatMessage(alice, 5, "unread"))
        assertFalse(chat.dirty)
        assertEquals("read", chat.toStore()?.text, "nor does it go out in another write")
    }

    @Test
    fun readingItTakesThePreviewAlong() {
        val chat = conversation(stored = stored("before", 3), lastReadMs = 3, latestMs = 3).hears(chatMessage(alice, 5, "read now")).reads(5)
        assertTrue(chat.dirty)
        assertEquals(stored("read now", 5), chat.toStore())
    }

    @Test
    fun readingUpToAnOlderMessageLeavesTheFilesPreview() {
        val chat = conversation(stored = stored("before", 3), lastReadMs = 3, latestMs = 3)
            .hears(chatMessage(alice, 5, "read")).hears(chatMessage(alice, 6, "unread")).reads(5)
        assertEquals("before", chat.toStore()?.text)
    }

    @Test
    fun ourOwnMessageMarksOnceTheServerHasIt() {
        val sending = conversation(stored = stored("before", 3), lastReadMs = 3, latestMs = 3)
            .hears(chatMessage(me, 5, "mine", isPendingSend = true, isOnServer = false))
        assertFalse(sending.dirty)
        assertEquals("before", sending.toStore()?.text)

        val sent = sending.hears(chatMessage(me, 5, "mine"))
        assertTrue(sent.dirty)
        assertEquals(stored("mine", 5, from = me), sent.toStore())
    }

    @Test
    fun aMessageThatFailedFirstMarksWhenItIsSentAfterAll() {
        val failed = conversation(latestMs = 3).hears(chatMessage(me, 5, "mine", isFailedSend = true, isOnServer = false))
        assertFalse(failed.dirty)
        assertTrue(failed.hears(chatMessage(me, 5, "mine")).dirty)
    }

    @Test
    fun ourOwnMessageSentFromAnotherDeviceDoesNotMark() {
        val chat = conversation(stored = stored("before", 3), lastReadMs = 3, latestMs = 3).hears(chatMessage(me, 5, "from my phone"))
        assertFalse(chat.dirty)
        assertFalse(chat.hears(chatMessage(me, 5, "from my phone")).dirty, "heard again, for a tick")
        assertFalse(conversation(latestMs = 3).updateWithLatestMessage(chatMessage(me, 5, "from my phone"), me).dirty, "or found after a sync")
        assertEquals("from my phone", chat.toStore()?.text, "a write that goes out anyway has it")
    }

    @Test
    fun aSentMessageConfirmedByASyncMarksToo() {
        val sending = conversation(latestMs = 3).hears(chatMessage(me, 5, "mine", isPendingSend = true, isOnServer = false))
        assertTrue(sending.updateWithLatestMessage(chatMessage(me, 5, "mine"), me).dirty)
    }

    @Test
    fun anEditOfTheStoredMessageMarks() {
        val chat = conversation(stored = stored("typo", 5), lastReadMs = 5, latestMs = 5).hears(chatMessage(alice, 5, "fixed", isEdited = true))
        assertTrue(chat.dirty)
        assertEquals(stored("fixed", 5), chat.toStore())
    }

    @Test
    fun ourOwnEditMarksOnceTheServerHasIt() {
        val chat = conversation(stored = stored("typo", 5, from = me), lastReadMs = 5, latestMs = 5)
        val editing = chat.hears(chatMessage(me, 5, "fixed", isEdited = true, isPendingSend = true))
        assertEquals("fixed", editing.lastMessage?.text)
        assertFalse(editing.dirty)
        assertTrue(editing.hears(chatMessage(me, 5, "fixed", isEdited = true)).dirty)
    }

    @Test
    fun anEditOfAMessageTheFileDoesNotHaveDoesNotMark() {
        val chat = conversation(lastReadMs = 5, latestMs = 5).hears(chatMessage(me, 5, "typo"))
        val edited = chat.hears(chatMessage(me, 5, "fixed", isEdited = true, isPendingSend = true)).hears(chatMessage(me, 5, "fixed", isEdited = true))
        assertFalse(edited.dirty)
    }

    @Test
    fun aDeletionOfTheStoredMessageMarksAndLeavesNoText() {
        val deleted = chatMessage(alice, 5, "Deleted File", isDeleted = true)
        val chat = conversation(stored = stored("secret", 5), lastReadMs = 5, latestMs = 5).hears(deleted)
        assertTrue(chat.dirty)
        assertEquals("deleted", chat.toStore()?.kind)
        assertNull(chat.toStore()?.text)
        assertTrue(conversation(stored = stored("secret", 5)).updateWithLatestMessage(deleted, me).dirty, "found after a sync")
    }

    @Test
    fun theStoredMessageIsPutRightBehindANewerUnreadOne() {
        val chat = conversation(stored = stored("secret", 5), lastReadMs = 5, latestMs = 5)
            .hears(chatMessage(alice, 6, "unread"))
            .hears(chatMessage(alice, 5, "Deleted File", isDeleted = true))
        assertEquals("unread", chat.lastMessage?.text)
        assertTrue(chat.dirty)
        assertEquals("deleted", chat.toStore()?.kind)
    }

    @Test
    fun aReactionOrATickOnTheStoredMessageDoesNotMark() {
        val chat = conversation(stored = stored("hi", 5), lastReadMs = 5, latestMs = 5).hears(chatMessage(alice, 5, "hi"))
        assertFalse(chat.hears(chatMessage(alice, 5, "hi")).dirty)
    }

    @Test
    fun aPreviewAnotherAppVersionWordedDifferentlyDoesNotMark() {
        val stored = conversation(stored = stored("cut shor", 5), lastReadMs = 5, latestMs = 5)
        assertFalse(stored.updateWithLatestMessage(chatMessage(alice, 5, "cut shorter"), me).dirty, "or each start writes every chat")
        assertFalse(stored.hears(chatMessage(alice, 5, "cut shorter")).dirty)
    }

    @Test
    fun removingTheStoredMessagePutsTheOneBeforeItInItsPlace() {
        val chat = conversation(stored = stored("secret", 5, from = me), lastReadMs = 5, latestMs = 5).hears(chatMessage(me, 5, "secret"))
            .withLastActiveMessage(chatMessage(me, 3, "before"), 3, me, removedAtMs = 5)
        assertEquals("before", chat.lastMessage?.text)
        assertTrue(chat.dirty)
        assertEquals(stored("before", 3, from = me), chat.toStore())
    }

    @Test
    fun removingTheOnlyMessageLeavesNone() {
        val chat = conversation(stored = stored("secret", 5, from = me), lastReadMs = 5, latestMs = 5, hasHadMessages = true)
            .withLastActiveMessage(null, null, me, removedAtMs = 5)
        assertNull(chat.lastMessage)
        assertTrue(chat.dirty)
        assertNull(chat.toStore())
    }

    @Test
    fun removingAnEarlierMessageDoesNotMark() {
        val last = chatMessage(me, 5, "last")
        val chat = conversation(stored = stored("last", 5, from = me), lastReadMs = 5, latestMs = 5).hears(last)
            .withLastActiveMessage(last, 5, me, removedAtMs = 3)
        assertFalse(chat.dirty)
        assertEquals("last", chat.toStore()?.text)
    }

    @Test
    fun aKindThisAppDoesNotKnowClearsAnOlderPreviewButNotTheNewerAppsOwn() {
        val unknown = chatMessage(alice, 5, "Unknown message", MessageContent.Unknown(999))
        val chat = conversation(stored = stored("before", 3), lastReadMs = 3, latestMs = 3).hears(unknown).reads(5)
        assertNull(chat.lastMessage)
        assertNotNull(chat.lastMessageHere?.unstoredContent)
        assertNull(chat.toStore())

        val newer = LastMessagePreview(UnixTimeUtc(5), alice, "hologram", "x")
        assertEquals(newer, chat.previewToStore(newer))
        assertFalse(conversation(stored = newer, lastReadMs = 5, latestMs = 5).hears(unknown).dirty)
    }

    @Test
    fun aMessageThisAppCouldNotReadIsNotStored() {
        val chat = conversation(stored = stored("before", 3), lastReadMs = 9, latestMs = 3)
            .hears(chatMessage(alice, 5, "Failed to parse message from server", isUnreadable = true))
        assertEquals("before", chat.toStore()?.text)
    }

    // endregion
    // region the write and the file coming back

    @Test
    fun anOlderPreviewNeverReplacesANewerOneInTheFile() {
        val chat = conversation(lastReadMs = 5, latestMs = 5).hears(chatMessage(alice, 5, "older"))
        assertEquals("newer", chat.previewToStore(stored("newer", 6))?.text, "another device wrote it meanwhile")
    }

    @Test
    fun anotherDevicesOlderWriteIsPutBackWithTheNextOne() {
        val chat = conversation(stored = stored("newer", 6), lastReadMs = 6, latestMs = 6).hears(chatMessage(alice, 6, "newer"))
        val overwritten = chat.reconciledWithRemote(chat.lastRead, stored("older", 5))
        assertEquals("newer", overwritten.lastMessage?.text)
        assertFalse(overwritten.dirty, "no write of its own")
        assertEquals("newer", overwritten.toStore()?.text)
    }

    @Test
    fun whatChangedDuringTheWriteStaysOwed() {
        val pushed = conversation(stored = stored("typo", 5), lastReadMs = 5, latestMs = 5).hears(chatMessage(alice, 5, "fixed"))
        assertFalse(pushed.clearedDirtyIfUnchanged(5, stored("fixed", 5)).dirty)
        assertTrue(pushed.hears(chatMessage(alice, 5, "fixed twice", isEdited = true)).clearedDirtyIfUnchanged(5, stored("fixed", 5)).dirty)
    }

    @Test
    fun aFileFromElsewhereDoesNotForgetWhatIsOwed() {
        val owing = conversation(stored = stored("secret", 5), lastReadMs = 5, latestMs = 5)
            .hears(chatMessage(alice, 6, "unread")).hears(chatMessage(alice, 5, "", isDeleted = true))
        val sameFile = conversation(id = owing.id, stored = stored("secret", 5), lastReadMs = 5, latestMs = 5, hasHadMessages = true)

        listOf(
            mergeConversationFileUpdate(owing, sameFile, Instant.fromEpochMilliseconds(0)).merged,
            mergeReloadedConversationRow(disk = sameFile, prior = owing).merged,
        ).forEach {
            assertTrue(it.dirty)
            assertEquals("deleted", it.toStore()?.kind)
            assertEquals("unread", it.lastMessage?.text)
        }
    }

    @Test
    fun anotherDevicesWriteOfTheSameSettlesIt() {
        val owing = conversation(stored = stored("secret", 5), lastReadMs = 5, latestMs = 5).hears(chatMessage(alice, 5, "", isDeleted = true))
        val written = assertNotNull(owing.toStore())
        val settled = owing.reconciledWithRemote(owing.lastRead, written)
        assertFalse(settled.dirty)
        assertEquals(written, settled.storedPreview)
    }

    @Test
    fun aFilesPreviewReachesTheRowWithTheFile() {
        val row = conversation(latestMs = 3)
        val file = conversation(id = row.id, stored = stored("read on my phone", 5), latestMs = 5, hasHadMessages = true)
        assertEquals("read on my phone", mergeConversationFileUpdate(row, file, Instant.fromEpochMilliseconds(0)).merged.lastMessage?.text)
        assertEquals("read on my phone", mergeReloadedConversationRow(disk = file, prior = row).merged.lastMessage?.text)
    }

    // endregion
}

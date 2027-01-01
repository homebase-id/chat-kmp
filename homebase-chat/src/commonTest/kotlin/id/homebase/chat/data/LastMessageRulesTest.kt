package id.homebase.chat.data

import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.agentui.AgentUiDescriptor
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.applyIncomingMessageBump
import id.homebase.chat.services.convo.mergeConversationFileUpdate
import id.homebase.chat.services.convo.mergeReloadedConversationRow
import id.homebase.chat.services.convo.withLastActiveMessage
import id.homebase.chat.services.convo.withLoadedLastMessages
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

    private fun ConversationUiModel.toStore(inFile: LastMessagePreview? = storedPreview) = previewToStore(inFile, newestMessage, lastRead)

    private val ConversationUiModel.isMarked get() = dirty || previewDue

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
        assertFalse(chat.isMarked)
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
        assertFalse(chat.isMarked)
        assertEquals("read", chat.toStore()?.text, "nor does it go out in another write")
    }

    @Test
    fun readingItTakesThePreviewAlong() {
        val chat = conversation(stored = stored("before", 3), lastReadMs = 3, latestMs = 3).hears(chatMessage(alice, 5, "read now")).reads(5)
        assertTrue(chat.isMarked)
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
        assertFalse(sending.isMarked)
        assertEquals("before", sending.toStore()?.text)

        val sent = sending.hears(chatMessage(me, 5, "mine"))
        assertTrue(sent.isMarked)
        assertEquals(stored("mine", 5, from = me), sent.toStore())
    }

    @Test
    fun aMessageThatFailedFirstMarksWhenItIsSentAfterAll() {
        val failed = conversation(latestMs = 3).hears(chatMessage(me, 5, "mine", isFailedSend = true, isOnServer = false))
        assertFalse(failed.isMarked)
        assertTrue(failed.hears(chatMessage(me, 5, "mine")).isMarked)
    }

    @Test
    fun ourOwnMessageSentFromAnotherDeviceDoesNotMark() {
        val chat = conversation(stored = stored("before", 3), lastReadMs = 3, latestMs = 3).hears(chatMessage(me, 5, "from my phone"))
        assertFalse(chat.isMarked)
        assertFalse(chat.hears(chatMessage(me, 5, "from my phone")).isMarked, "heard again, for a tick")
        assertFalse(conversation(latestMs = 3).updateWithLatestMessage(chatMessage(me, 5, "from my phone"), me).isMarked, "or found after a sync")
        assertEquals("from my phone", chat.toStore()?.text, "a write that goes out anyway has it")
    }

    @Test
    fun aSentMessageConfirmedByASyncMarksToo() {
        val sending = conversation(latestMs = 3).hears(chatMessage(me, 5, "mine", isPendingSend = true, isOnServer = false))
        assertTrue(sending.updateWithLatestMessage(chatMessage(me, 5, "mine"), me).isMarked)
    }

    @Test
    fun anEditOfTheStoredMessageMarks() {
        val chat = conversation(stored = stored("typo", 5), lastReadMs = 5, latestMs = 5).hears(chatMessage(alice, 5, "fixed", isEdited = true))
        assertTrue(chat.isMarked)
        assertEquals(stored("fixed", 5), chat.toStore())
    }

    @Test
    fun ourOwnEditMarksOnceTheServerHasIt() {
        val chat = conversation(stored = stored("typo", 5, from = me), lastReadMs = 5, latestMs = 5)
        val editing = chat.hears(chatMessage(me, 5, "fixed", isEdited = true, isPendingSend = true))
        assertEquals("fixed", editing.lastMessage?.text)
        assertFalse(editing.isMarked)
        assertTrue(editing.hears(chatMessage(me, 5, "fixed", isEdited = true)).isMarked)
    }

    @Test
    fun anEditOfAMessageTheFileDoesNotHaveDoesNotMark() {
        val chat = conversation(lastReadMs = 5, latestMs = 5).hears(chatMessage(me, 5, "typo"))
        val edited = chat.hears(chatMessage(me, 5, "fixed", isEdited = true, isPendingSend = true)).hears(chatMessage(me, 5, "fixed", isEdited = true))
        assertFalse(edited.isMarked)
    }

    @Test
    fun aDeletionOfTheStoredMessageMarksAndLeavesNoText() {
        val deleted = chatMessage(alice, 5, "Deleted File", isDeleted = true)
        val chat = conversation(stored = stored("secret", 5), lastReadMs = 5, latestMs = 5).hears(deleted)
        assertTrue(chat.isMarked)
        assertEquals("deleted", chat.toStore()?.kind)
        assertNull(chat.toStore()?.text)
        assertTrue(conversation(stored = stored("secret", 5)).updateWithLatestMessage(deleted, me).isMarked, "found after a sync")
    }

    @Test
    fun theStoredMessageIsPutRightBehindANewerUnreadOne() {
        val chat = conversation(stored = stored("secret", 5), lastReadMs = 5, latestMs = 5)
            .hears(chatMessage(alice, 6, "unread"))
            .hears(chatMessage(alice, 5, "Deleted File", isDeleted = true))
        assertEquals("unread", chat.lastMessage?.text)
        assertTrue(chat.isMarked)
        assertEquals("deleted", chat.toStore()?.kind)
    }

    @Test
    fun aReactionOrATickOnTheStoredMessageDoesNotMark() {
        val chat = conversation(stored = stored("hi", 5), lastReadMs = 5, latestMs = 5).hears(chatMessage(alice, 5, "hi"))
        assertFalse(chat.hears(chatMessage(alice, 5, "hi")).isMarked)
    }

    @Test
    fun aPreviewAnotherAppVersionWordedDifferentlyDoesNotMark() {
        val stored = conversation(stored = stored("cut shor", 5), lastReadMs = 5, latestMs = 5)
        assertFalse(stored.updateWithLatestMessage(chatMessage(alice, 5, "cut shorter"), me).isMarked, "or each start writes every chat")
        assertFalse(stored.hears(chatMessage(alice, 5, "cut shorter")).isMarked)
    }

    @Test
    fun removingTheStoredMessagePutsTheOneBeforeItInItsPlace() {
        val chat = conversation(stored = stored("secret", 5, from = me), lastReadMs = 5, latestMs = 5).hears(chatMessage(me, 5, "secret"))
            .withLastActiveMessage(chatMessage(me, 3, "before"), 3, me, removedAtMs = 5)
        assertEquals("before", chat.lastMessage?.text)
        assertTrue(chat.isMarked)
        assertEquals(stored("before", 3, from = me), chat.toStore())
    }

    @Test
    fun removingTwoInARowShowsTheOneBeforeThem() {
        val chat = conversation(stored = stored("third", 5, from = me), lastReadMs = 5, latestMs = 5).hears(chatMessage(me, 5, "third"))
            .withLastActiveMessage(chatMessage(me, 4, "second"), 4, me, removedAtMs = 5)
            .withLastActiveMessage(chatMessage(me, 3, "first"), 3, me, removedAtMs = 4)
        assertEquals("first", chat.lastMessage?.text)
        assertEquals("first", chat.toStore()?.text)
    }

    @Test
    fun removingTheOnlyMessageLeavesNone() {
        val chat = conversation(stored = stored("secret", 5, from = me), lastReadMs = 5, latestMs = 5, hasHadMessages = true)
            .withLastActiveMessage(null, null, me, removedAtMs = 5)
        assertNull(chat.lastMessage)
        assertTrue(chat.isMarked)
        assertNull(chat.toStore())
    }

    @Test
    fun removingAnEarlierMessageDoesNotMark() {
        val last = chatMessage(me, 5, "last")
        val chat = conversation(stored = stored("last", 5, from = me), lastReadMs = 5, latestMs = 5).hears(last)
            .withLastActiveMessage(last, 5, me, removedAtMs = 3)
        assertFalse(chat.isMarked)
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
        assertEquals(newer, chat.toStore(newer))
        assertFalse(conversation(stored = newer, lastReadMs = 5, latestMs = 5).hears(unknown).isMarked)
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
        assertEquals("newer", chat.toStore(stored("newer", 6))?.text, "another device wrote it meanwhile")
    }

    @Test
    fun anotherDevicesOlderWriteIsPutBackWithTheNextOne() {
        val chat = conversation(stored = stored("newer", 6), lastReadMs = 6, latestMs = 6).hears(chatMessage(alice, 6, "newer"))
        val overwritten = chat.copy(storedPreview = stored("older", 5))
        assertEquals("newer", overwritten.lastMessage?.text)
        assertFalse(overwritten.isMarked, "no write of its own")
        assertEquals("newer", overwritten.toStore()?.text)
    }

    @Test
    fun aFileFromElsewhereDoesNotForgetWhatIsOwed() {
        val owing = conversation(stored = stored("secret", 5), lastReadMs = 5, latestMs = 5)
            .hears(chatMessage(alice, 6, "unread")).hears(chatMessage(alice, 5, "", isDeleted = true))
        val sameFile = conversation(id = owing.id, stored = stored("secret", 5), lastReadMs = 5, latestMs = 5, hasHadMessages = true)

        listOf(
            mergeConversationFileUpdate(owing, sameFile),
            mergeReloadedConversationRow(disk = sameFile, prior = owing).merged,
        ).forEach {
            assertTrue(it.isMarked)
            assertEquals("deleted", it.toStore()?.kind)
            assertEquals("unread", it.lastMessage?.text)
        }
    }

    @Test
    fun anEditedAgentCardMarks() {
        fun card(title: String, rev: Int) = chatMessage(alice, 5, messageContent = MessageContent.AgentUi(AgentUiDescriptor(fallback = "f", title = title, rev = rev)))
        val chat = conversation(lastReadMs = 5, latestMs = 5).hears(card("Draft", 0)).let { it.copy(storedPreview = it.toStore(null)) }
        assertFalse(chat.isMarked)
        val edited = chat.hears(card("Done", 1))
        assertTrue(edited.isMarked)
        assertEquals("Done", edited.toStore()?.text)
        assertFalse(edited.copy(previewDue = false).hears(card("Done", 2)).isMarked, "the title stayed")
    }

    @Test
    fun whatARowHeardDuringALoadStays() {
        val quiet = conversation(latestMs = 5)
        val deleted = conversation(stored = stored("secret", 5), lastReadMs = 5, latestMs = 5)
        val read = conversation(latestMs = 5)
        val behind = conversation(latestMs = 5)
        val before = listOf(quiet, deleted, read, behind)
        val loaded = before.map { it.updateWithLatestMessage(chatMessage(alice, 5, "secret"), me) }
        val inserted = conversation()
        val now = listOf(
            quiet,
            deleted.hears(chatMessage(alice, 5, "", isDeleted = true)),
            read.reads(5),
            behind.hears(chatMessage(alice, 3, "an older one")),
            inserted,
        )

        val rows = withLoadedLastMessages(now, before, loaded)
        assertEquals("secret", rows[0].lastMessage?.text)
        assertEquals("deleted", rows[1].lastMessage?.kind)
        assertTrue(rows[1].previewDue)
        assertEquals("deleted", rows[1].toStore()?.kind)
        assertEquals("secret", rows[2].lastMessage?.text)
        assertTrue(rows[2].dirty)
        assertEquals("secret", rows[3].lastMessage?.text)
        assertEquals(inserted, rows[4])
    }

    /** [was] as a load finds it, which then puts [message] in it; its mark is cleared meanwhile. */
    private fun clearedWhileLoading(was: ConversationUiModel, message: MessageUiModel): ConversationUiModel =
        was.copy(previewDue = false).let { withLoadedLastMessages(listOf(it), listOf(was), listOf(it.updateWithLatestMessage(message, me))).single() }

    @Test
    fun aMarkClearedDuringALoadStaysCleared() {
        val due = conversation(stored = stored("read", 5), lastReadMs = 5, latestMs = 5).copy(previewDue = true)
        assertFalse(clearedWhileLoading(due, chatMessage(alice, 5, "read")).isMarked)

        val unread = clearedWhileLoading(due, chatMessage(alice, 6, "unread"))
        assertEquals("unread", unread.lastMessage?.text)
        assertFalse(unread.isMarked, "nor does an unread message bring it back")
    }

    @Test
    fun aRowNothingHappenedToIsAsTheLoadHasItAndKeepsItsMark() {
        val due = conversation(stored = stored("read", 5), lastReadMs = 5, latestMs = 5).copy(previewDue = true)
        val unmarked = due.copy(previewDue = false)
        val rows = listOf(due)
        assertEquals(rows, withLoadedLastMessages(rows, rows, listOf(unmarked)))

        val loaded = unmarked.updateWithLatestMessage(chatMessage(alice, 6, "unread"), me)
        assertEquals(listOf(loaded.copy(previewDue = true)), withLoadedLastMessages(rows, rows, listOf(loaded)))
    }

    @Test
    fun aMarkTheLoadItselfMakesIsKept() {
        val edited = clearedWhileLoading(conversation(stored = stored("typo", 5), latestMs = 5), chatMessage(alice, 5, "fixed", isEdited = true))
        assertEquals("fixed", edited.storedPreview?.text)
        assertTrue(edited.previewDue)
    }

    @Test
    fun aMarkClearedDuringALoadIsBackWhenTheLoadMakesItsOwn() {
        val due = conversation(stored = stored("typo", 5), latestMs = 5).copy(previewDue = true)
        assertTrue(clearedWhileLoading(due, chatMessage(alice, 5, "fixed", isEdited = true)).previewDue, "the file's message was edited")

        val sending = due.hears(chatMessage(me, 6, "mine", isPendingSend = true, isOnServer = false))
        assertTrue(clearedWhileLoading(sending, chatMessage(me, 6, "mine")).previewDue, "our server got ours")
    }

    @Test
    fun aFilesPreviewReachesTheRowWithTheFile() {
        val row = conversation(latestMs = 3)
        val file = conversation(id = row.id, stored = stored("read on my phone", 5), latestMs = 5, hasHadMessages = true)
        assertEquals("read on my phone", mergeConversationFileUpdate(row, file).lastMessage?.text)
        assertEquals("read on my phone", mergeReloadedConversationRow(disk = file, prior = row).merged.lastMessage?.text)
    }

    // endregion
}

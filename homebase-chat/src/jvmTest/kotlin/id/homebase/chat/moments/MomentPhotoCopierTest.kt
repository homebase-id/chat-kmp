package id.homebase.chat.moments

import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageStreamTestFixture
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.chat.services.testConversation
import id.homebase.chat.services.uniqueId
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** PHOTOS_SYNC.md section 3.6, "When": which moments reach Photos, once each, never backfilled. */
class MomentPhotoCopierTest {
    private val chat = ChatMessageStreamTestFixture.conversationId
    private val anna = "anna.test"
    private val ben = "ben.test"
    private val hashA = Uuid.random()
    private val hashB = Uuid.random()

    private var known = true
    private var namesKnown = true
    private var conversation: ConversationUiModel = testConversation(chat, ChatMessageStreamTestFixture.testDomain, listOf(anna)).copy(name = "Anna")
    private var flagOn = true
    private var now = 0L

    private val library = object : MomentPhotoLibrary {
        var readyNow = true
        var failNext = false
        val copied = mutableListOf<MomentCopyItem>()
        val albums = mutableMapOf<Uuid, String>()
        val renamed = mutableListOf<Pair<Uuid, String>>()
        var sends = 0

        override val ready = flowOf(true)

        override fun storedName(name: String) = name.trim()

        override suspend fun send() {
            sends++
        }

        override suspend fun isReady() = readyNow

        override suspend fun copy(item: MomentCopyItem): MomentCopyOutcome {
            if (failNext) {
                failNext = false
                error("offline")
            }
            copied += item
            albums[item.albumId] = item.albumName
            return MomentCopyOutcome.Copied
        }

        override suspend fun albumNames() = albums.toMap()

        override suspend fun rename(albumId: Uuid, name: String) {
            renamed += albumId to name
            albums[albumId] = name
        }
    }

    private val ledger = object : MomentCopyLedger {
        var since: Long? = null
        val handled = mutableSetOf<Pair<Uuid, String>>()

        override suspend fun copiesSince() = since

        override suspend fun startCopying(atMs: Long) {
            since = atMs
        }

        override suspend fun handled(momentIds: List<Uuid>) = handled.filterTo(mutableSetOf()) { it.first in momentIds }

        override suspend fun markHandled(momentId: Uuid, payloadKey: String) {
            handled += momentId to payloadKey
        }

        val done = mutableSetOf<Uuid>()

        override suspend fun done(momentIds: List<Uuid>) = done.filterTo(mutableSetOf()) { it in momentIds }

        override suspend fun markDone(momentId: Uuid) {
            done += momentId
        }
    }

    private fun media(vararg keys: String) = keys.map { PayloadDescriptor(key = it, contentType = "image/jpeg") }

    private fun HomebaseFile.with(dataType: Int, content: String, payloads: List<PayloadDescriptor>) = copy(
        fileMetadata = fileMetadata.copy(appData = fileMetadata.appData.copy(dataType = dataType, content = content), payloads = payloads),
    )

    private suspend fun ChatMessageStreamTestFixture.photos(at: Long, hashes: Map<String, Uuid>, keys: List<String>): Uuid {
        val content = OdinSystemSerializer.serialize(MessageAppData(version = 1, sourceHashesJson = MessageAppData.sourceHashesJson(hashes)))
        val file = buildMessageFile(at, author = anna).with(0, content, media(*keys.toTypedArray()))
        commit(file)
        return file.uniqueId()
    }

    private suspend fun ChatMessageStreamTestFixture.moment(at: Long, descriptor: MomentDescriptor, payloads: List<PayloadDescriptor> = emptyList(), deleted: Boolean = false): Uuid {
        val content = MessageContentParser.serialize(MessageContent.Moment(descriptor))
        val file = buildMessageFile(at, author = ben).with(ChatProtocol.ChatMomentMessageDataType, content, payloads)
        commit(if (deleted) file.copy(fileState = FileState.Deleted) else file)
        return file.uniqueId()
    }

    private fun withCopier(block: suspend ChatMessageStreamTestFixture.(copier: MomentPhotoCopier, momentsNow: suspend () -> List<MessageUiModel>) -> Unit) = runTest {
        val f = ChatMessageStreamTestFixture.build(this)
        val copier = MomentPhotoCopier(
            library = library,
            enabled = { flagOn },
            ledger = ledger,
            messagesOf = { conversationId, ids -> f.stream.getMessages(ids, conversationId).records },
            onDevice = { ids ->
                f.dbm.driveMainIndex.selectByIdentityAndDriveAndUniqueIds(ChatMessageStreamTestFixture.testIdentityId, ChatMessageStreamTestFixture.chatDriveId, ids)
                    .mapNotNullTo(HashSet()) { it.uniqueId }
            },
            conversationOf = { id -> conversation.takeIf { known && it.id == id } },
            albumNameOf = { it.name.takeIf { namesKnown } },
            writer = { _, _ -> { true } },
            now = { now },
        )
        try {
            f.block(copier) { f.stream.fetchMessages(chat, datatypesAnyOf = listOf(ChatProtocol.ChatMomentMessageDataType)).records }
        } finally {
            f.close()
        }
    }

    @Test
    fun eachItemOfANewMomentGoesToItsChatsAlbumOnceWithItsSourceHash() = withCopier { copier, moments ->
        val target = photos(1_000, mapOf("chat_web0" to hashA), listOf("chat_web0", "chat_web1"))
        val shared = moment(2_000, MomentDescriptor.shared("Temple", mapOf("chat_web0" to hashB)), media("chat_web0"))
        val marked = moment(3_000, MomentDescriptor(target = target, keys = null))

        copier.copy(moments())
        copier.copy(moments())

        assertEquals(3, library.copied.size, "a second pass, a re-sync or a reaction copies nothing again")
        assertEquals(1, library.sends, "one send for a run's copies, none for a run with nothing new")
        assertTrue(library.copied.all { it.albumId == chat && it.albumName == "Anna" }, "the album is the conversation's id")
        val byKey = library.copied.groupBy { it.sentAtMs }
        assertEquals(hashB, byKey.getValue(2_000).single().sourceHash)
        assertEquals(listOf(hashA, null), byKey.getValue(1_000).map { it.sourceHash }, "the marked message's photos, an unhashed one too")
        assertEquals(setOf(shared to "chat_web0", marked to "chat_web0", marked to "chat_web1"), ledger.handled)
        assertEquals(setOf(shared, marked), ledger.done, "a scan reads them no more")
        assertEquals(listOf(target, target), byKey.getValue(1_000).map { it.sourceMessageId })
    }

    @Test
    fun anOlderSendersMomentWithoutHashesIsStillCopied() = withCopier { copier, moments ->
        moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))

        copier.copy(moments())

        assertNull(library.copied.single().sourceHash)
    }

    @Test
    fun withTheSettingOffNothingIsCopiedAndTurningItOnDoesntBackfill() = withCopier { copier, moments ->
        conversation = conversation.copy(copiesMomentsToPhotos = false)
        moment(2_000, MomentDescriptor.shared("", mapOf("chat_web0" to hashA)), media("chat_web0"))

        copier.copy(moments())
        conversation = conversation.copy(copiesMomentsToPhotos = true)
        copier.copy(moments())

        assertTrue(library.copied.isEmpty())
    }

    @Test
    fun momentsFromBeforePhotosWasReadyAreNeverCopied() = withCopier { copier, moments ->
        library.readyNow = false
        moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        copier.copy(moments())
        assertNull(ledger.since, "not ready yet: no start noted")

        library.readyNow = true
        now = 5_000
        copier.copy(moments())
        moment(6_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        copier.copy(moments())

        assertEquals(5_000, ledger.since)
        assertEquals(listOf(6_000L), library.copied.map { it.sentAtMs })
    }

    @Test
    fun aMomentThatArrivesLateIsCopiedWhenTheServerMadeItAfterPhotosWasSetUp() = withCopier { copier, moments ->
        now = 1_500
        copier.photosSetUp()
        moment(1_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        now = 9_000

        copier.copy(moments())
        copier.photosSetUp()

        assertEquals(1_500, ledger.since, "set once, when Photos was set up")
        assertEquals(listOf(2_000L), library.copied.map { it.sentAtMs })
    }

    @Test
    fun aMomentWhoseChatIsntLoadedYetIsCopiedByALaterScan() = withCopier { copier, moments ->
        known = false
        val shared = moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        copier.copy(moments())
        assertTrue(library.copied.isEmpty())
        assertTrue(shared !in ledger.done)

        known = true
        copier.copy(moments())

        assertEquals(1, library.copied.size)
    }

    @Test
    fun whatCanNeverBeCopiedIsDoneAndOnlyAMarkedMessageNotSyncedYetIsWaitedFor() = withCopier { copier, moments ->
        val deletedTarget = buildMessageFile(500, author = anna).with(0, "{}", media("chat_web0"))
        commit(deletedTarget.copy(fileState = FileState.Deleted))
        val marksDeleted = moment(2_000, MomentDescriptor(target = deletedTarget.uniqueId(), keys = null))
        val sticker = photos(600, emptyMap(), emptyList())
        val marksNoMedia = moment(2_100, MomentDescriptor(target = sticker, keys = null))
        val marksUnsynced = moment(2_200, MomentDescriptor(target = Uuid.random(), keys = null))

        copier.copy(moments())

        assertTrue(library.copied.isEmpty())
        assertEquals(setOf(marksDeleted, marksNoMedia), ledger.done)
        assertTrue(marksUnsynced !in ledger.done)
    }

    @Test
    fun momentsAfterIExitedTheChatAreNeitherCopiedNorWaitedFor() = withCopier { copier, moments ->
        val before = moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        val after = moment(4_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        conversation = conversation.copy(exitedAt = kotlin.time.Instant.fromEpochMilliseconds(3_000))

        copier.copy(moments())

        assertEquals(listOf(2_000L), library.copied.map { it.sentAtMs })
        assertEquals(setOf(before, after), ledger.done)
    }

    @Test
    fun aChatWhoseNameCantBeToldYetWaits() = withCopier { copier, moments ->
        namesKnown = false
        val shared = moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        copier.copy(moments())
        assertTrue(library.copied.isEmpty())
        assertTrue(shared !in ledger.done)

        namesKnown = true
        copier.copy(moments())

        assertEquals(1, library.copied.size)
    }

    @Test
    fun aFailedCopyIsTriedAgainOnTheNextPass() = withCopier { copier, moments ->
        moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        library.failNext = true

        copier.copy(moments())
        assertTrue(library.copied.isEmpty())
        copier.copy(moments())

        assertEquals(1, library.copied.size)
    }

    @Test
    fun removingAMomentNeverTouchesItsCopy() = withCopier { copier, moments ->
        val shared = moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        copier.copy(moments())
        val copiedBefore = library.copied.toList()

        moment(3_000, MomentDescriptor.shared("", emptyMap()), media("chat_web1"), deleted = true)
        copier.copy(moments())

        assertEquals(copiedBefore, library.copied, "a deleted moment is no copy, and the library has nothing to delete with")
        assertEquals(setOf(shared to "chat_web0"), ledger.handled)
    }

    @Test
    fun withTheDeveloperFlagOffNothingIsCopied() = withCopier { copier, moments ->
        flagOn = false
        moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))

        copier.copy(moments())

        assertTrue(library.copied.isEmpty())
        assertNull(ledger.since)
    }

    @Test
    fun aRenamedGroupRenamesItsAlbumOnly() = withCopier { copier, moments ->
        moment(2_000, MomentDescriptor.shared("", emptyMap()), media("chat_web0"))
        copier.copy(moments())
        val other = testConversation(Uuid.random(), ChatMessageStreamTestFixture.testDomain, listOf(ben)).copy(name = "Ben")

        copier.rename(listOf(conversation.copy(name = " Anna "), other))
        assertTrue(library.renamed.isEmpty(), "an unchanged name, as the album keeps it, writes nothing")
        copier.rename(listOf(conversation.copy(name = "Summer Holiday Japan 26"), other.copy(name = "Benjamin")))

        assertEquals(listOf(chat to "Summer Holiday Japan 26"), library.renamed, "a chat with no album gets none")
    }
}

private suspend fun MomentPhotoCopier.copy(moments: List<MessageUiModel>) = copy { moments }

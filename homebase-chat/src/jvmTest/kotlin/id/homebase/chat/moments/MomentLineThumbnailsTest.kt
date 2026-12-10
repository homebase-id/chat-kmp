package id.homebase.chat.moments

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatMessageStreamTestFixture
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.SeedableConversationLookup
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.chat.services.uniqueId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class MomentLineThumbnailsTest {

    private val conversations = SeedableConversationLookup(ChatMessageStreamTestFixture.testDomain)
    private val anna = "anna.test"
    private val ben = "ben.test"

    private fun media(vararg keys: String) = keys.map { PayloadDescriptor(key = it, contentType = "image/jpeg") }

    private fun HomebaseFile.with(dataType: Int, content: String, payloads: List<PayloadDescriptor>) = copy(
        fileMetadata = fileMetadata.copy(
            appData = fileMetadata.appData.copy(dataType = dataType, content = content),
            payloads = payloads,
        ),
    )

    private suspend fun ChatMessageStreamTestFixture.photos(at: Long, author: String, vararg keys: String): Uuid {
        val content = OdinSystemSerializer.serialize(MessageAppData(version = 1))
        val file = buildMessageFile(at, author = author).with(0, content, media(*keys))
        commit(file)
        return file.uniqueId()
    }

    private suspend fun ChatMessageStreamTestFixture.moment(
        at: Long,
        author: String,
        descriptor: MomentDescriptor,
        payloads: List<PayloadDescriptor> = emptyList(),
    ): Uuid {
        val content = MessageContentParser.serialize(MessageContent.Moment(descriptor))
        val file = buildMessageFile(at, author = author).with(ChatProtocol.ChatMomentMessageDataType, content, payloads)
        commit(file)
        return file.uniqueId()
    }

    private fun shared() = MomentDescriptor.shared("", emptyMap())

    private fun withThumbnails(block: suspend ChatMessageStreamTestFixture.(suspend () -> Map<Uuid, MomentThumbnail>) -> Unit) =
        runTest {
            val f = ChatMessageStreamTestFixture.build(this)
            try {
                val stream = MomentStream(f.stream, conversations)
                f.block { momentThumbnails(stream.momentsIn(ChatMessageStreamTestFixture.conversationId)) }
            } finally {
                f.close()
            }
        }

    @Test
    fun aSharedMoment_showsItsOwnPayload() = withThumbnails { read ->
        val moment = moment(1_000, anna, shared(), media("chat_web0", "chat_web1"))

        val thumbnail = read().getValue(moment)
        assertEquals(moment, thumbnail.source.id)
        assertEquals("chat_web0", thumbnail.payload.key)
    }

    @Test
    fun aMark_showsItsTargetsChosenPhoto() = withThumbnails { read ->
        val target = photos(1_000, anna, "chat_web0", "chat_web1")
        val mark = moment(2_000, ben, MomentDescriptor(target = target, keys = listOf("chat_web1")))

        val thumbnail = read().getValue(mark)
        assertEquals(target, thumbnail.source.id)
        assertEquals("chat_web1", thumbnail.payload.key)
    }

    @Test
    fun aRetractedShare_showsNothing() = withThumbnails { read ->
        val moment = moment(1_000, anna, shared().copy(retracted = true), media("chat_web0"))

        assertNull(read()[moment])
    }

    @Test
    fun aMarkRetractedByThePhotosOwner_showsNothing() = withThumbnails { read ->
        val target = photos(1_000, anna, "chat_web0")
        val mark = moment(2_000, ben, MomentDescriptor(target = target))
        moment(3_000, anna, MomentDescriptor.retracting(mark, null))

        assertNull(read()[mark])
    }

    @Test
    fun aMarkWhoseTargetIsGone_showsNothing() = withThumbnails { read ->
        val mark = moment(1_000, ben, MomentDescriptor(target = Uuid.random()))

        assertNull(read()[mark])
    }

    @Test
    fun aGroupedLine_showsUpToThreeNewestFirst() = withThumbnails { read ->
        val ids = (1..4).map { moment(it * 1_000L, anna, shared(), media("chat_web0")) }
        val gone = moment(5_000, anna, shared().copy(retracted = true), media("chat_web0"))

        val shown = momentLineThumbnails(ids + gone, read())

        assertEquals(listOf(ids[3], ids[2], ids[1]), shown.map { it.source.id })
    }

    @Test
    fun aLineOfMomentsWithoutImages_showsNone() {
        assertEquals(emptyList(), momentLineThumbnails(listOf(Uuid.random(), Uuid.random()), emptyMap()))
    }
}

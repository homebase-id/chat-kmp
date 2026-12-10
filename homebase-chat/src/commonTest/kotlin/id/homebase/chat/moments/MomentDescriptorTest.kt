package id.homebase.chat.moments

import id.homebase.api.HomebaseProtocol
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.ActionPolicy
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class MomentDescriptorTest {

    private val hashA = Uuid.parse("5b0e1c2d-0000-4000-8000-00000000000a")
    private val hashB = Uuid.parse("9c41aa00-0000-4000-8000-00000000000b")
    private val target = Uuid.parse("0d6f0000-0000-4000-8000-000000000001")

    private fun roundTrip(descriptor: MomentDescriptor): MessageContent.Moment {
        val content = MessageContent.Moment(descriptor)
        assertEquals(ChatProtocol.ChatMomentMessageDataType, MessageContentParser.dataTypeFor(content))
        val json = MessageContentParser.serialize(content)
        return assertIs<MessageContent.Moment>(MessageContentParser.parse(ChatProtocol.ChatMomentMessageDataType, json))
    }

    @Test
    fun dataTypeIs221() = assertEquals(221, ChatProtocol.ChatMomentMessageDataType)

    @Test
    fun sharedAsMoment_roundTrips_withDescriptionAndHashes() {
        val descriptor = MomentDescriptor.shared("  Temple at dawn ", mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        val parsed = roundTrip(descriptor).descriptor!!
        assertEquals("Temple at dawn", parsed.description)
        assertNull(parsed.target)
        assertNull(parsed.keys)
        assertFalse(parsed.isMarkedAfterwards)
        assertEquals(mapOf("chat_web0" to hashA, "chat_web1" to hashB), parsed.sourceHashes)
    }

    @Test
    fun markedAfterwards_roundTrips_withTargetKeysAndHashes() {
        val descriptor = MomentDescriptor(
            target = target,
            keys = listOf("chat_web1"),
            sourceHashesJson = MessageAppData.sourceHashesJson(mapOf("chat_web1" to hashB)),
        )
        val parsed = roundTrip(descriptor).descriptor!!
        assertEquals(target, parsed.target)
        assertEquals(listOf("chat_web1"), parsed.keys)
        assertEquals(mapOf("chat_web1" to hashB), parsed.sourceHashes)
        assertTrue(parsed.isMarkedAfterwards)
    }

    @Test
    fun wire_carriesNoEnvelopeFields_andLeavesOutWhatIsAbsent() {
        val json = MessageContentParser.serialize(MessageContent.Moment(MomentDescriptor.shared("", emptyMap())))
        assertEquals("""{"schemaVersion":1}""", json)
    }

    @Test
    fun malformedJson_isAMomentWithoutDescriptor() {
        val parsed = MessageContentParser.parse(ChatProtocol.ChatMomentMessageDataType, "{not json")
        assertEquals(MessageContent.Moment(null), parsed)
        assertEquals(MomentDescriptor.LABEL, parsed?.displayLabel)
    }

    @Test
    fun invalidDescriptor_isAMomentWithoutDescriptor() {
        val keysWithoutTarget = """{"schemaVersion":1,"keys":["chat_web0"]}"""
        val blankKey = """{"schemaVersion":1,"target":"$target","keys":[" "]}"""
        val longDescription = """{"schemaVersion":1,"description":"${"x".repeat(MomentDescriptor.MAX_DESCRIPTION_CODEPOINTS + 1)}"}"""
        for (json in listOf(keysWithoutTarget, blankKey, longDescription)) {
            assertEquals(MessageContent.Moment(null), MessageContentParser.parse(ChatProtocol.ChatMomentMessageDataType, json), json)
        }
    }

    @Test
    fun aBadSourceHash_dropsOnlyItself() {
        val json = """{"schemaVersion":1,"sh":{"chat_web0":"$hashA","chat_web1":"nope","chat_web2":7}}"""
        val parsed = assertIs<MessageContent.Moment>(MessageContentParser.parse(ChatProtocol.ChatMomentMessageDataType, json))
        assertEquals(mapOf("chat_web0" to hashA), parsed.descriptor?.sourceHashes)
    }

    @Test
    fun aMomentIsQuietAndLockedDown() {
        val content = MessageContent.Moment(MomentDescriptor.shared("Temple", emptyMap()))
        assertFalse(content.pushesToRecipient)
        assertEquals(MomentDescriptor.LABEL, content.notificationLabel)
        assertEquals("Temple", content.displayLabel)
        assertEquals(ActionPolicy.StructuredOneShot, content.actions)
        assertTrue(MessageContentParser.usesRawHeaderContent(content))
    }

    @Test
    fun theFullestDescriptor_staysFarUnderTheHeaderBudget() {
        val keys = (0 until MomentDescriptor.MAX_ITEMS).map { "chat_web$it" }
        val descriptor = MomentDescriptor(
            description = "😀".repeat(MomentDescriptor.MAX_DESCRIPTION_CODEPOINTS),
            target = target,
            keys = keys,
            sourceHashesJson = MessageAppData.sourceHashesJson(keys.associateWith { Uuid.random() }),
        )
        assertTrue(descriptor.isValid())
        val json = MessageContentParser.serialize(MessageContent.Moment(descriptor))
        assertTrue(HomebaseProtocol.encryptedHeaderContentBytes(json) < ChatProtocol.MaxHeaderContentBytes * 3 / 4, json)
    }
}

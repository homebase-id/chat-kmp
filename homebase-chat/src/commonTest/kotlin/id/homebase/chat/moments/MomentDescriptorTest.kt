package id.homebase.chat.moments

import id.homebase.api.HomebaseProtocol
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.ActionPolicy
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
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
    fun aSharedMomentTakesAHashFoundAtEncryptionBesideItsOwn() {
        val photo = Uuid.random()
        val video = Uuid.random()
        val shared = MomentDescriptor.shared("beach", mapOf("chat_web0" to photo)).withSourceHashes(mapOf("chat_web1" to video))
        assertEquals(mapOf("chat_web0" to photo, "chat_web1" to video), shared.sourceHashes)
        assertEquals("beach", shared.description)
        val content = MomentDescriptor.contentWithSourceHashes(OdinSystemSerializer.serialize(MomentDescriptor.shared("beach", mapOf("chat_web0" to photo))), mapOf("chat_web1" to video))
        assertEquals(shared, OdinSystemSerializer.deserialize<MomentDescriptor>(content))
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
        assertEquals(ActionPolicy.StructuredOneShot.copy(allowCopy = false, allowPin = false), content.actions)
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

    @Test
    fun theRetractedFlagAndTheRetraction_roundTrip() {
        val retracted = MomentDescriptor.shared("Temple", mapOf("chat_web0" to hashA)).copy(retracted = true)
        assertEquals(retracted, roundTrip(retracted).descriptor)
        val moment = Uuid.random()
        val retraction = MomentDescriptor.retracting(moment, listOf("chat_web1"))
        assertEquals(retraction, roundTrip(retraction).descriptor)
        assertEquals("""{"schemaVersion":1,"keys":["chat_web1"],"retracts":"$moment"}""", MessageContentParser.serialize(MessageContent.Moment(retraction)))
        assertTrue(retraction.isRetraction)
        assertFalse(retraction.isShared)
    }

    @Test
    fun invalidShapes_areRefused() {
        assertFalse(MomentDescriptor(target = Uuid.random(), retracts = Uuid.random()).isValid())
        assertFalse(MomentDescriptor(target = Uuid.random(), retracted = true).isValid())
        assertFalse(MomentDescriptor(retracts = Uuid.random(), retracted = true).isValid())
        assertTrue(MomentDescriptor(retracts = Uuid.random(), keys = listOf("chat_web0")).isValid())
        assertNull(MessageContentParser.parse(ChatProtocol.ChatMomentMessageDataType, """{"schemaVersion":1,"target":"${Uuid.random()}","retracts":"${Uuid.random()}"}""").let { (it as MessageContent.Moment).descriptor })
    }

    /** The descriptor as the app before this change read it. */
    @Serializable
    private data class OlderMomentDescriptor(
        val schemaVersion: Int = 1,
        val description: String? = null,
        val target: Uuid? = null,
        val keys: List<String>? = null,
        @SerialName("sh") val sourceHashesJson: JsonElement? = null,
    )

    @Test
    fun anOlderParser_readsTheNewShapes_ignoringTheNewFields() {
        val retracted = MessageContentParser.serialize(
            MessageContent.Moment(MomentDescriptor.shared("Temple", mapOf("chat_web0" to hashA)).copy(retracted = true)),
        )
        assertEquals("Temple", OdinSystemSerializer.deserialize<OlderMomentDescriptor>(retracted).description)
        val retraction = MessageContentParser.serialize(MessageContent.Moment(MomentDescriptor.retracting(Uuid.random(), null)))
        val old = OdinSystemSerializer.deserialize<OlderMomentDescriptor>(retraction)
        assertNull(old.target)
        assertNull(old.keys)
    }
}

package id.homebase.chat.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import kotlinx.collections.immutable.toImmutableList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MomentShareTest {

    private val me = OdinId("me.test")
    private val anna = OdinId("anna.test")
    private val ben = OdinId("ben.test")
    private val hashA = Uuid.random()
    private val hashB = Uuid.random()
    private val hashC = Uuid.random()
    private val noon = Instant.parse("2026-11-14T12:00:00Z")

    private fun photo(key: String) = PayloadDescriptor(key = key, contentType = "image/jpeg")

    private fun message(
        author: OdinId?,
        hashes: Map<String, Uuid>,
        created: Instant = noon,
        content: MessageContent? = null,
        isDeleted: Boolean = false,
        isPendingSend: Boolean = false,
    ) = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = Uuid.NIL,
        content = "",
        userDate = created,
        modified = null,
        created = created,
        originalAuthor = author,
        sender = author,
        displayName = "",
        localReadTimestamp = null,
        isPendingSend = isPendingSend,
        versionTag = Uuid.NIL,
        messageAppData = MessageAppData(sourceHashesJson = MessageAppData.sourceHashesJson(hashes)),
        reactionPreview = null,
        previewThumbnail = null,
        payloads = hashes.keys.map(::photo).toImmutableList(),
        keyHeader = KeyHeader.empty(),
        hasMore = false,
        messageContent = content,
        dataType = if (content is MessageContent.Moment) ChatProtocol.ChatMomentMessageDataType else 0,
        isDeleted = isDeleted,
    )

    private fun plan(hashes: List<Uuid?>, loaded: List<MessageUiModel>, stream: Set<Any> = emptySet()) =
        planMomentShare(hashes, loaded, stream, me)

    @Test
    fun noMatch_sharesEveryItem() {
        val annas = message(anna, mapOf("chat_web0" to hashC))
        assertEquals(MomentSharePlan(listOf(0, 1), emptyList()), plan(listOf(hashA, hashB), listOf(annas)))
    }

    @Test
    fun anItemSomeoneElseSent_becomesAMarkOfThatPayload_theRestAreShared() {
        val annas = message(anna, mapOf("chat_web0" to hashC, "chat_web1" to hashB))
        assertEquals(
            MomentSharePlan(listOf(0), listOf(MomentPointer(annas, listOf("chat_web1")))),
            plan(listOf(hashA, hashB), listOf(annas)),
        )
    }

    @Test
    fun everyItemMatched_onlyMarks_oneMarkPerMessage_wholeSetAsNull() {
        val annas = message(anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        val bens = message(ben, mapOf("chat_web0" to hashC))
        assertEquals(
            MomentSharePlan(emptyList(), listOf(MomentPointer(annas, null), MomentPointer(bens, null))),
            plan(listOf(hashB, hashC, hashA), listOf(annas, bens)),
        )
    }

    @Test
    fun unreadHashes_areShared() {
        val annas = message(anna, mapOf("chat_web0" to hashA))
        assertEquals(MomentSharePlan(listOf(0, 1), emptyList()), plan(listOf(null, null), listOf(annas)))
        assertEquals(
            MomentSharePlan(listOf(0), listOf(MomentPointer(annas, null))),
            plan(listOf(null, hashA), listOf(annas)),
        )
    }

    @Test
    fun myOwnCopy_isShared_notMarked() {
        assertEquals(MomentSharePlan(listOf(0), emptyList()), plan(listOf(hashA), listOf(message(me, mapOf("chat_web0" to hashA)))))
        assertEquals(MomentSharePlan(listOf(0), emptyList()), plan(listOf(hashA), listOf(message(null, mapOf("chat_web0" to hashA)))))
    }

    @Test
    fun aDeletedUnsentOrMomentMessage_isNotPointedAt() {
        val deleted = message(anna, mapOf("chat_web0" to hashA), isDeleted = true)
        val sending = message(anna, mapOf("chat_web0" to hashA), isPendingSend = true)
        val moment = message(
            anna, mapOf("chat_web0" to hashA),
            content = MessageContent.Moment(MomentDescriptor.shared("", mapOf("chat_web0" to hashA))),
        )
        assertEquals(MomentSharePlan(listOf(0), emptyList()), plan(listOf(hashA), listOf(deleted, sending, moment)))
    }

    @Test
    fun alreadyInTheStream_isLeftOut() {
        val annas = message(anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        assertEquals(
            MomentSharePlan(emptyList(), listOf(MomentPointer(annas, listOf("chat_web1")))),
            plan(listOf(hashA, hashB), listOf(annas), stream = setOf(hashA)),
        )
    }

    @Test
    fun theEarliestCopy_isPointedAt() {
        val later = message(ben, mapOf("chat_web0" to hashA), created = noon + 5.minutes)
        val earlier = message(anna, mapOf("chat_web0" to hashA))
        assertEquals(listOf(MomentPointer(earlier, null)), plan(listOf(hashA), listOf(later, earlier)).marks)
    }

    @Test
    fun theSamePickTwice_marksThePayloadOnce() {
        val annas = message(anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        assertEquals(listOf(MomentPointer(annas, listOf("chat_web0"))), plan(listOf(hashA, hashA), listOf(annas)).marks)
    }

    @Test
    fun toggle_isOffByDefault_andLeavesTheSettingAlone() {
        val setting = SendQuality(MediaQuality.STANDARD, MediaQuality.HD)
        assertFalse(MomentToggle().on)
        assertEquals(setting, MomentToggle().qualityFor(setting))
        assertEquals(MomentToggle(), MomentToggle().withQuality(SendQuality.Standard))
    }

    @Test
    fun turningItOn_movesStandardToHd_andLeavesHigherAlone() {
        val on = MomentToggle().toggled(SendQuality(MediaQuality.STANDARD, MediaQuality.STANDARD))
        assertTrue(on.on)
        assertEquals(SendQuality(MediaQuality.HD, MediaQuality.HD), on.qualityFor(SendQuality.Standard))
        val original = SendQuality(MediaQuality.ORIGINAL, MediaQuality.HD)
        assertEquals(original, MomentToggle().toggled(original).qualityFor(original))
    }

    @Test
    fun theUserCanSwitchBack_andTurningItOffRestoresTheSetting() {
        val setting = SendQuality.Standard
        val back = MomentToggle().toggled(setting).withQuality(SendQuality(MediaQuality.STANDARD, MediaQuality.HD))
        assertEquals(SendQuality(MediaQuality.STANDARD, MediaQuality.HD), back.qualityFor(setting))
        val off = back.toggled(setting)
        assertFalse(off.on)
        assertEquals(setting, off.qualityFor(setting))
        assertEquals(SendQuality(MediaQuality.HD, MediaQuality.HD), off.toggled(setting).qualityFor(setting))
    }
}

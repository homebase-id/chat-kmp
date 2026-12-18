package id.homebase.chat.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.DescriptorContentV1
import id.homebase.api.image.ImageSize
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import kotlinx.collections.immutable.toImmutableList
import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.crypto.PhotoUniqueId
import id.homebase.api.file.JvmFileOperationsProvider
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.ChatMessageSenderServiceTestFixture
import id.homebase.chat.services.builder.AttachmentInput
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.assertNull
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.image.ArgbImage
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.image.ImageOutput
import id.homebase.api.image.ImageUtils
import id.homebase.api.image.renderImages
import kotlin.test.Test
import kotlin.test.assertIs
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

    private val conversation = Uuid.random()
    private val photoSize = ImageSize(1600, 1200)

    private fun photo(key: String, width: Int = 1600, height: Int = 1200, original: Boolean = false) = PayloadDescriptor(
        key = key,
        contentType = "image/jpeg",
        descriptorContent = DescriptorContentV1(
            kind = DescriptorContentV1.Kind.IMAGE, pixelWidth = width, pixelHeight = height, original = if (original) 1 else 0,
        ).encode(),
    )

    private fun video(key: String, durationMs: Long = 10_000) = PayloadDescriptor(
        key = key,
        contentType = "video/mp4",
        descriptorContent = DescriptorContentV1(
            kind = DescriptorContentV1.Kind.VIDEO, original = 0, pixelWidth = 1920, pixelHeight = 1080,
            video = DescriptorContentV1.Video(durationMs = durationMs, codec = "video/mp4"),
        ).encode(),
    )

    private fun pick(hash: Uuid?, size: ImageSize? = photoSize, edited: Boolean = false) =
        MomentPick(hash = hash, isVideo = false, size = size, edited = edited)

    private fun message(
        author: OdinId?,
        hashes: Map<String, Uuid>,
        created: Instant = noon,
        content: MessageContent? = null,
        isDeleted: Boolean = false,
        isPendingSend: Boolean = false,
        payloads: List<PayloadDescriptor> = hashes.keys.map { photo(it) },
        conversationId: Uuid = conversation,
    ) = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = conversationId,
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
        payloads = payloads.toImmutableList(),
        keyHeader = KeyHeader.empty(),
        hasMore = false,
        messageContent = content,
        dataType = if (content is MessageContent.Moment) ChatProtocol.ChatMomentMessageDataType else 0,
        isDeleted = isDeleted,
    )

    private fun plan(hashes: List<Uuid?>, loaded: List<MessageUiModel>, stream: Set<Any> = emptySet(), mine: Set<Any> = emptySet()) =
        planPicks(hashes.map { pick(it) }, loaded, stream, mine)

    private fun planPicks(
        picks: List<MomentPick>,
        loaded: List<MessageUiModel>,
        stream: Set<Any> = emptySet(),
        mine: Set<Any> = emptySet(),
        samePicture: (Int, PayloadDescriptor) -> Boolean = { _, _ -> true },
    ) = runBlocking {
        planMomentShare(
            picks, conversation, loaded, ConversationMoments(conversation, mediaKeys = stream + mine, myMediaKeys = mine), me,
        ) { index, payload -> samePicture(index, payload) }
    }

    @Test
    fun noMatch_sharesEveryItem() {
        val annas = message(anna, mapOf("chat_web0" to hashC))
        assertEquals(MomentSharePlan(listOf(0, 1), emptyList()), plan(listOf(hashA, hashB), listOf(annas)))
    }

    @Test
    fun anItemSomeoneElseSent_becomesAMarkOfThatPayload_theRestAreShared() {
        val annas = message(anna, mapOf("chat_web0" to hashC, "chat_web1" to hashB))
        assertEquals(
            MomentSharePlan(listOf(0), listOf(MomentPointer(annas, listOf("chat_web1"), listOf(1)))),
            plan(listOf(hashA, hashB), listOf(annas)),
        )
    }

    @Test
    fun everyItemMatched_onlyMarks_oneMarkPerMessage() {
        val annas = message(anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        val bens = message(ben, mapOf("chat_web0" to hashC))
        assertEquals(
            MomentSharePlan(
                emptyList(),
                listOf(MomentPointer(annas, listOf("chat_web1", "chat_web0"), listOf(0, 2)), MomentPointer(bens, listOf("chat_web0"), listOf(1))),
            ),
            plan(listOf(hashB, hashC, hashA), listOf(annas, bens)),
        )
    }

    @Test
    fun unreadHashes_areShared() {
        val annas = message(anna, mapOf("chat_web0" to hashA))
        assertEquals(MomentSharePlan(listOf(0, 1), emptyList()), plan(listOf(null, null), listOf(annas)))
        assertEquals(
            MomentSharePlan(listOf(0), listOf(MomentPointer(annas, listOf("chat_web0"), listOf(1)))),
            plan(listOf(null, hashA), listOf(annas)),
        )
    }

    @Test
    fun beforeTheMomentsAreRead_everythingIsShared() {
        val annas = message(anna, mapOf("chat_web0" to hashA))
        assertEquals(
            MomentSharePlan(listOf(0, 1), emptyList()),
            runBlocking { planMomentShare(listOf(pick(hashB), pick(hashA)), conversation, listOf(annas), null, me) { _, _ -> true } },
        )
    }

    @Test
    fun myOwnCopy_isShared_notMarked() {
        assertEquals(MomentSharePlan(listOf(0), emptyList()), plan(listOf(hashA), listOf(message(me, mapOf("chat_web0" to hashA)))))
        assertEquals(MomentSharePlan(listOf(0), emptyList()), plan(listOf(hashA), listOf(message(null, mapOf("chat_web0" to hashA)))))
    }

    @Test
    fun aDeletedUnsentMomentOrOtherChatsMessage_isNotPointedAt() {
        val deleted = message(anna, mapOf("chat_web0" to hashA), isDeleted = true)
        val sending = message(anna, mapOf("chat_web0" to hashA), isPendingSend = true)
        val moment = message(
            anna, mapOf("chat_web0" to hashA),
            content = MessageContent.Moment(MomentDescriptor.shared("", mapOf("chat_web0" to hashA))),
        )
        val elsewhere = message(anna, mapOf("chat_web0" to hashA), conversationId = Uuid.random())
        assertEquals(MomentSharePlan(listOf(0), emptyList()), plan(listOf(hashA), listOf(deleted, sending, moment, elsewhere)))
    }

    @Test
    fun alreadyInTheStream_isLeftOut_whenVerifiedOrMine() {
        val annas = message(anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        assertEquals(
            MomentSharePlan(emptyList(), listOf(MomentPointer(annas, listOf("chat_web1"), listOf(1)))),
            plan(listOf(hashA, hashB), listOf(annas), stream = setOf(hashA)),
        )
        assertEquals(MomentSharePlan(emptyList(), emptyList()), plan(listOf(hashA), listOf(annas), stream = setOf(hashA)))
        assertEquals(MomentSharePlan(listOf(1), emptyList()), plan(listOf(hashC, hashB), emptyList(), mine = setOf(hashC)))
    }

    @Test
    fun someoneElsesStreamHash_withoutAVerifiedMatch_isShared() {
        assertEquals(MomentSharePlan(listOf(0, 1), emptyList()), plan(listOf(hashC, hashB), emptyList(), stream = setOf(hashC)))
        val annas = message(anna, mapOf("chat_web0" to hashA))
        assertEquals(
            MomentSharePlan(listOf(0), emptyList()),
            planPicks(listOf(pick(hashA)), listOf(annas), stream = setOf(hashA), samePicture = { _, _ -> false }),
        )
    }

    @Test
    fun aHashOnlySomeoneElsesMomentHolds_isLeftOutOnlyWhenItLooksAlike() {
        val held = ConversationMoments(conversation, mediaKeys = setOf(hashC), othersMedia = mapOf(hashC to photo("chat_web0")))
        fun planWith(same: Boolean) = runBlocking {
            planMomentShare(listOf(pick(hashC), pick(hashB)), conversation, emptyList(), held, me) { _, _ -> same }
        }
        assertEquals(MomentSharePlan(listOf(1), emptyList()), planWith(true))
        assertEquals(MomentSharePlan(listOf(0, 1), emptyList()), planWith(false))
        val otherShape = runBlocking {
            planMomentShare(listOf(pick(hashC, size = ImageSize(1200, 1600))), conversation, emptyList(), held, me) { _, _ -> true }
        }
        assertEquals(listOf(0), otherShape.share)
    }

    @Test
    fun aPictureThatDoesntLookAlike_isShared() {
        val annas = message(anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        assertEquals(
            MomentSharePlan(listOf(0), listOf(MomentPointer(annas, listOf("chat_web1"), listOf(1)))),
            planPicks(listOf(pick(hashA), pick(hashB)), listOf(annas), samePicture = { index, _ -> index == 1 }),
        )
    }

    private fun gradient(width: Int, height: Int, flip: Boolean = false) = ArgbImage(
        IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            val v = if (flip) 255 - x * 255 / width else x * 255 / width
            (0xFF shl 24) or (v shl 16) or ((y * 255 / height) shl 8) or 0x40
        },
        width, height,
    )

    @Test
    fun meanAbsoluteDifference_rules() {
        val a = gradient(4, 3)
        assertEquals(0.0, meanAbsoluteDifference(a, a))
        assertNull(meanAbsoluteDifference(a, gradient(3, 4)))
        val black = ArgbImage(IntArray(4) { 0xFF000000.toInt() }, 2, 2)
        val white = ArgbImage(IntArray(4) { -1 }, 2, 2)
        assertEquals(255.0, meanAbsoluteDifference(black, white))
    }

    @Test
    fun looksLike_matchesTheSamePicture_andRefusesAnother() = runTest {
        val picture = ImageUtils.encodeArgbToPng(gradient(400, 300))
        val preview = renderImages(picture) {
            listOf(ImageOutput(width = 20, height = 15, quality = 60, maxBytes = Int.MAX_VALUE))
        }.images.single()
        val thumb = ThumbnailDescriptor(pixelWidth = preview.width, pixelHeight = preview.height, content = Base64Bytes(preview.bytes))
        assertTrue(looksLike(picture, thumb))
        assertFalse(looksLike(ImageUtils.encodeArgbToPng(gradient(400, 300, flip = true)), thumb))
        assertFalse(looksLike(picture, ThumbnailDescriptor()))
    }

    @Test
    fun anEditedPick_isAlwaysShared() {
        val annas = message(anna, mapOf("chat_web0" to hashA))
        assertEquals(MomentSharePlan(listOf(0), emptyList()), planPicks(listOf(pick(hashA, edited = true)), listOf(annas)))
        assertEquals(MomentSharePlan(listOf(0), emptyList()), planPicks(listOf(pick(hashA, edited = true)), emptyList(), setOf(hashA)))
    }

    @Test
    fun aHashWhosePayloadDisagrees_isShared() {
        val annas = message(anna, mapOf("chat_web0" to hashA))
        assertEquals(listOf(0), planPicks(listOf(pick(hashA, size = ImageSize(1200, 1600))), listOf(annas)).share, "other shape")
        assertEquals(listOf(0), planPicks(listOf(pick(hashA, size = ImageSize(800, 600))), listOf(annas)).share, "smaller than sent")
        assertEquals(listOf(0), planPicks(listOf(pick(hashA, size = null)), listOf(annas)).share, "size unknown")
        assertEquals(
            listOf(0),
            planPicks(listOf(MomentPick(hashA, isVideo = true, size = ImageSize(1920, 1080))), listOf(annas)).share,
            "a video against a photo",
        )
    }

    @Test
    fun payloadAgreement_rules() {
        val pick = pick(hashA, size = ImageSize(4000, 3000))
        assertTrue(pick.agreesWith(photo("k", 1600, 1200)))
        assertFalse(pick.agreesWith(photo("k", 1600, 1200, original = true)))
        assertTrue(pick.agreesWith(photo("k", 4000, 3000, original = true)))
        assertFalse(pick.agreesWith(PayloadDescriptor(key = "k", contentType = "image/jpeg")))
        val clip = MomentPick(hashA, isVideo = true, size = ImageSize(480, 270), durationMs = 10_400)
        assertTrue(clip.agreesWith(video("k")))
        assertFalse(clip.agreesWith(video("k", durationMs = 30_000)))
        assertFalse(clip.copy(size = ImageSize(270, 480)).agreesWith(video("k")))
    }

    @Test
    fun theEarliestAgreeingCopy_isPointedAt() {
        val later = message(ben, mapOf("chat_web0" to hashA), created = noon + 5.minutes)
        val earlier = message(anna, mapOf("chat_web0" to hashA))
        val earliestDisagrees = message(anna, mapOf("chat_web0" to hashA), created = noon - 5.minutes, payloads = listOf(photo("chat_web0", 900, 1200)))
        assertEquals(listOf(MomentPointer(earlier, listOf("chat_web0"), listOf(0))), plan(listOf(hashA), listOf(later, earlier, earliestDisagrees)).marks)
    }

    @Test
    fun theSamePickTwice_marksThePayloadOnce() {
        val annas = message(anna, mapOf("chat_web0" to hashA, "chat_web1" to hashB))
        assertEquals(listOf(MomentPointer(annas, listOf("chat_web0"), listOf(0, 1))), plan(listOf(hashA, hashA), listOf(annas)).marks)
    }

    private val fileOps = JvmFileOperationsProvider()

    private fun hashOf(bytes: ByteArray) = PhotoUniqueId.fromContentDigests(listOf(Blake3Hasher().apply { update(bytes) }.digest()))

    private suspend fun picked(bytes: ByteArray) =
        AttachmentInput(filePath = fileOps.writeBytesToTempFile(bytes, "moment_share_", ".jpg"), contentType = "image/jpeg")

    private suspend fun ChatMessageSenderService.shareOrMark(
        attachments: List<AttachmentInput>,
        loaded: List<MessageUiModel>,
        shareId: Uuid = Uuid.random(),
        sendShare: ShareSender = { it() },
        onSending: suspend (Uuid) -> Unit = {},
        onNothingToShare: () -> Unit = {},
        mark: suspend (MomentPointer, String?) -> MomentMarkResult,
    ) = shareOrMarkMoment(
        conversationId = conversation,
        description = "Temple at dawn",
        attachments = attachments,
        picks = attachments.map { pick(null) },
        loaded = loaded,
        moments = ConversationMoments(conversation),
        self = me,
        fileOperationsProvider = fileOps,
        quality = SendQuality.Standard,
        mark = mark,
        samePicture = { _, _ -> true },
        shareId = shareId,
        sendShare = sendShare,
        onSending = onSending,
        onNothingToShare = onNothingToShare,
    )

    @Test
    fun onlyMarks_theCaptionGoesToTheFirstMarkSent() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val one = byteArrayOf(1, 2, 3)
            val two = byteArrayOf(4, 5, 6)
            val annas = message(anna, mapOf("chat_web0" to hashOf(one)))
            val bens = message(ben, mapOf("chat_web0" to hashOf(two)))
            val sent = mutableListOf<Pair<Uuid, String?>>()
            val outcome = service.shareOrMark(listOf(picked(one), picked(two)), listOf(annas, bens)) { pointer, description ->
                if (pointer.target == annas) MomentMarkResult.AlreadyMoment else MomentMarkResult.Sent.also { sent += pointer.target.id to description }
            }
            assertEquals(MomentShareOutcome.Shared, outcome)
            assertEquals(listOf<Pair<Uuid, String?>>(bens.id to "Temple at dawn"), sent)
            assertEquals(0L, fixture.outboxRowCount())
        }
    }

    @Test
    fun nothingSent_isAlreadyAMoment() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val one = byteArrayOf(1, 2, 3)
            val outcome = service.shareOrMark(listOf(picked(one)), listOf(message(anna, mapOf("chat_web0" to hashOf(one))))) { _, _ -> MomentMarkResult.AlreadyMoment }
            assertEquals(MomentShareOutcome.AlreadyMoment, outcome)
        }
    }

    @Test
    fun theShareGoesFirst_aFailedShareLeavesTheMarks_andTheCaptionMovesToThem() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val one = byteArrayOf(1, 2, 3)
            val annas = message(anna, mapOf("chat_web0" to hashOf(one)))
            val order = mutableListOf<String?>()
            val outcome = service.shareOrMark(listOf(picked(byteArrayOf(9, 9, 9)), picked(one)), listOf(annas)) { _, description ->
                order += description
                MomentMarkResult.Sent
            }
            val partial = assertIs<MomentShareOutcome.Partial>(outcome)
            assertEquals(MomentSharePart.Share, partial.failed)
            assertEquals(listOf(0), partial.unsent)
            assertTrue(partial.captionSent)
            assertEquals(listOf<String?>("Temple at dawn"), order)
        }
    }

    @Test
    fun theShareGoesAsItsGivenId_insideSendShare_whoseFailureIsTheShares() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val shareId = Uuid.random()
            val sending = mutableListOf<Uuid>()
            var wrapped = 0
            val outcome = service.shareOrMark(
                listOf(picked(byteArrayOf(9, 9, 9))),
                emptyList(),
                shareId = shareId,
                sendShare = { send -> wrapped++; send() },
                onSending = { sending += it },
            ) { _, _ -> MomentMarkResult.Sent }
            assertIs<MomentShareOutcome.Failed>(outcome)
            assertEquals(1, wrapped)
            assertEquals(listOf(shareId), sending)
        }
    }

    @Test
    fun onlyMarks_neverStartAShare() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val one = byteArrayOf(1, 2, 3)
            var wrapped = 0
            val order = mutableListOf<String>()
            val outcome = service.shareOrMark(
                listOf(picked(one)),
                listOf(message(anna, mapOf("chat_web0" to hashOf(one)))),
                sendShare = { send -> wrapped++; send() },
                onNothingToShare = { order += "nothing to share" },
            ) { _, _ -> order += "mark"; MomentMarkResult.AlreadyMoment }
            assertEquals(MomentShareOutcome.AlreadyMoment, outcome)
            assertEquals(0, wrapped)
            assertEquals(listOf("nothing to share", "mark"), order)
        }
    }

    @Test
    fun aFailedMark_afterASentPart_isPartial_andEveryMarkIsTried() = runTest {
        ChatMessageSenderServiceTestFixture().use { fixture ->
            val service = fixture.build(scope = this)
            val one = byteArrayOf(1, 2, 3)
            val two = byteArrayOf(4, 5, 6)
            val annas = message(anna, mapOf("chat_web0" to hashOf(one)))
            val bens = message(ben, mapOf("chat_web0" to hashOf(two)))
            val tried = mutableListOf<Uuid>()
            val outcome = service.shareOrMark(listOf(picked(one), picked(two)), listOf(annas, bens)) { pointer, _ ->
                tried += pointer.target.id
                if (pointer.target == annas) error("offline") else MomentMarkResult.Sent
            }
            assertEquals(MomentSharePart.Marks, assertIs<MomentShareOutcome.Partial>(outcome).failed)
            assertEquals(listOf(annas.id, bens.id), tried)
            val failed = service.shareOrMark(listOf(picked(one)), listOf(annas)) { _, _ -> error("offline") }
            assertIs<MomentShareOutcome.Failed>(failed)
            assertEquals(listOf(0), assertIs<MomentShareOutcome.Partial>(outcome).unsent)
            for (result in listOf(MomentMarkResult.Busy, MomentMarkResult.NotLoaded)) {
                val notSent = service.shareOrMark(listOf(picked(one)), listOf(annas)) { _, _ -> result }
                assertEquals(result, assertIs<MomentMarkNotSent>(assertIs<MomentShareOutcome.Failed>(notSent).error).result)
            }
        }
    }

    private val chatSetting = SendQuality.Standard
    private val momentSetting = SendQuality(MediaQuality.HD, MediaQuality.HD)

    @Test
    fun toggle_isOffByDefault_andUsesTheChatSetting() {
        assertFalse(MomentToggle().on)
        assertEquals(chatSetting, MomentToggle().qualityFor(chatSetting))
    }

    @Test
    fun turningItOn_startsFromTheMomentsSetting() {
        val on = MomentToggle().toggled(momentSetting)
        assertTrue(on.on)
        assertEquals(momentSetting, on.qualityFor(chatSetting))
    }

    @Test
    fun turningItOff_restoresTheChatSetting() {
        val off = MomentToggle(SendQuality.Standard).toggled(momentSetting)
        assertFalse(off.on)
        assertEquals(chatSetting, off.qualityFor(chatSetting))
    }
}

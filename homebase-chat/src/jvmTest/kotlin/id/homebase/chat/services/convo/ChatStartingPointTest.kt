package id.homebase.chat.services.convo

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class ChatStartingPointTest {

    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_800_000_000_000L

    private fun conversation(arrivedAt: Long? = null, readTime: Long? = null, updated: Long = now, fileType: Int = ChatProtocol.ConversationFileType) = saying(
        OdinSystemSerializer.serialize(
            ConversationLocalAppDataJson(lastReadTime = readTime?.let(::UnixTimeUtc), lastReadArrivedAt = arrivedAt?.let(::UnixTimeUtc)),
        ),
        updated, fileType,
    )

    private fun saying(local: String, updated: Long = now, fileType: Int = ChatProtocol.ConversationFileType): HomebaseFile =
        file(Uuid.random(), fileType, content = "{}", sender = OdinId("owner.test"), updated = updated).let {
            it.copy(fileMetadata = it.fileMetadata.copy(localAppData = id.homebase.api.client.drives.files.LocalAppMetadata(content = local)))
        }

    private fun of(vararg files: HomebaseFile) = newestReadArrival(files.toList())?.milliseconds

    @Test
    fun itIsTheNewestArrivalOfAll() =
        assertEquals(now - 5, of(conversation(arrivedAt = now - 90 * day), conversation(arrivedAt = now - 5), conversation(arrivedAt = now - day), conversation()))

    @Test
    fun oneThatOnlyKnowsItsReadTimeCountsADayEarlier() {
        assertEquals(now - 3 * day, of(conversation(readTime = now - 2 * day)))
        assertEquals(now - 2 * day, of(conversation(readTime = now - 2 * day), conversation(arrivedAt = now - 2 * day)))
        assertEquals(now - 9 * day, of(conversation(arrivedAt = now - 9 * day, readTime = now)), "its own arrival time goes before the read time")
    }

    @Test
    fun aSendersClockFarAheadDoesntPutItInTheFuture() =
        assertEquals(now - 100, of(conversation(readTime = now + 30 * day, updated = now - 100)))

    @Test
    fun withNothingReadThereIsNone() {
        assertNull(of())
        assertNull(of(conversation(), saying("not json"), conversation(arrivedAt = now, fileType = ChatProtocol.ConversationAdminFileType)))
    }
}

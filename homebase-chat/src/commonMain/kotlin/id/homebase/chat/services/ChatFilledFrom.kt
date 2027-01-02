package id.homebase.chat.services

import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.serialization.UuidSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OdinDatabase
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

private val FILLED_FROM_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0107")

/** A chat is on this device to its very start, perhaps without the deleted messages it starts with. */
internal val CHAT_START = TimeRowCursor.startOf(UnixTimeUtc.ZeroTime)

/**
 * From when on every message of a chat is on this device, by when it was sent. An older one can be here too, brought by an
 * edit or a reaction, with others missing around it. The row is our server's, among messages sent in the same millisecond.
 */
object ChatFilledFrom {

    /**
     * [allChats] is what the first sync left; [chats] the ones filled further from our server. [fromNewestAt] is when those that
     * were filled from the newest on asked for it, by this device's clock.
     */
    @Serializable
    private data class Stored(
        val allChats: TimeRowCursor? = null,
        val chats: Map<@Serializable(with = UuidSerializer::class) Uuid, TimeRowCursor> = emptyMap(),
        val fromNewestAt: Map<@Serializable(with = UuidSerializer::class) Uuid, UnixTimeUtc> = emptyMap(),
    ) {
        fun of(conversationId: Uuid) = chats[conversationId] ?: allChats
    }

    /** Null when nothing says so: a device that synced before this was kept, for a chat it asked our server nothing about since. */
    internal suspend fun of(dbm: DatabaseManager, conversationId: Uuid): TimeRowCursor? =
        dbm.keyValue.selectByKey(FILLED_FROM_KEY)?.data_?.decode()?.of(conversationId)

    /**
     * Where to ask our server from for what is older. What the first sync left is by our server's clock, and a sender's can run
     * ahead: a message it didn't bring may say it was sent after that. So the first time a chat asks a day later than that.
     */
    internal suspend fun askFrom(dbm: DatabaseManager, conversationId: Uuid): TimeRowCursor? =
        dbm.keyValue.selectByKey(FILLED_FROM_KEY)?.data_?.decode()
            ?.let { stored -> stored.chats[conversationId] ?: stored.allChats?.let { TimeRowCursor.startOf(it.time.addDays(1)) } }

    /**
     * A fresh sync that [began] then brought every message sent since [completeSince]. What a chat was filled to before says
     * nothing now, as others may be missing in between; one filled from the newest on while the sync ran has no such gap.
     */
    fun startOver(db: OdinDatabase, completeSince: UnixTimeUtc, began: UnixTimeUtc) {
        val stored = db.stored()
        val since = TimeRowCursor.startOf(completeSince)
        db.save(
            Stored(
                allChats = since,
                chats = stored.chats.filter { (id, filledFrom) -> filledFrom < since && stored.fromNewestAt[id]?.let { it >= began } == true },
            ),
        )
    }

    /**
     * Every message between [from] (null: [askedAt]) and [to] is here. Nothing moves when a fresh sync since then left a gap
     * above [from].
     */
    internal fun moveDown(db: OdinDatabase, conversationId: Uuid, from: TimeRowCursor?, to: TimeRowCursor, askedAt: UnixTimeUtc) {
        val stored = db.stored()
        val now = stored.of(conversationId)
        if (now != null && (to >= now || from != null && from < now)) return
        db.save(
            stored.copy(
                chats = stored.chats + (conversationId to to),
                fromNewestAt = if (from == null) stored.fromNewestAt + (conversationId to askedAt) else stored.fromNewestAt,
            ),
        )
    }

    private fun OdinDatabase.stored() = keyValueQueries.selectByKey(FILLED_FROM_KEY).executeAsOneOrNull()?.data_?.decode() ?: Stored()

    private fun ByteArray.decode() = OdinSystemSerializer.deserialize<Stored>(decodeToString())

    private fun OdinDatabase.save(value: Stored) {
        keyValueQueries.upsertValue(FILLED_FROM_KEY, OdinSystemSerializer.serialize(value).encodeToByteArray())
    }
}

/** Which of two is the later. Without a row it's after every message of its millisecond, as our server reads it newest first. */
internal operator fun TimeRowCursor.compareTo(other: TimeRowCursor) =
    compareValuesBy(this, other, { it.time }, { it.row ?: Long.MAX_VALUE })

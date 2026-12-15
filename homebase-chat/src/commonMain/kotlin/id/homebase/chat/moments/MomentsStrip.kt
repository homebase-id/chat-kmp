package id.homebase.chat.moments

import id.homebase.api.common.OdinId
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What a chat's moments strip shows. */
data class MomentsStrip(
    val unseenCount: Int,
    /** Who posted the unseen moments, newest first, at most [MaxMomentsStripPeople]. */
    val people: List<MomentsStripPerson>,
    /** Where a tap opens the viewer: the oldest unseen moment, else the newest. */
    val openAt: Uuid,
)

data class MomentsStripPerson(val odinId: OdinId, val name: String)

const val MaxMomentsStripPeople = 3

/** The strip for my stream [moments] against the chat's [seenUpTo]; null when there are none. */
fun momentsStrip(moments: List<ChatMoment>, seenUpTo: Instant?, self: OdinId?): MomentsStrip? {
    val newest = moments.maxByOrNull { it.message.created } ?: return null
    val unseen = moments.filter { it.isUnseen(seenUpTo, self) }.sortedByDescending { it.message.created }
    val people = unseen
        .mapNotNull { moment ->
            moment.message.postedBy(self)?.let { MomentsStripPerson(it, moment.message.displayName.ifBlank { it.domainName }) }
        }
        .distinctBy { it.odinId }
        .take(MaxMomentsStripPeople)
    return MomentsStrip(unseen.size, people, (unseen.lastOrNull() ?: newest).momentMessageId)
}

/** Someone else's moment the server stamped after [seenUpTo]; the sender can't set `created`. */
fun ChatMoment.isUnseen(seenUpTo: Instant?, self: OdinId?): Boolean =
    canBeUnseen(self) && (seenUpTo == null || message.created > seenUpTo)

/** Only someone else's moment is ever unseen, so only theirs moves the seen-up-to. */
fun ChatMoment.canBeUnseen(self: OdinId?): Boolean = !message.isPostedBy(self)

fun showsMomentsStrip(hasStrip: Boolean, atEnd: Boolean, searching: Boolean): Boolean = hasStrip && atEnd && !searching

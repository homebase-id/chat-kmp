package id.homebase.chat.moments

import id.homebase.api.common.OdinId
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What a chat's Moments button shows. */
data class MomentsStrip(
    val unseenCount: Int,
    /** Where a tap opens the viewer: the oldest unseen moment, else the newest. */
    val openAt: Uuid,
)

/** The button for my stream [moments] against the chat's [seenUpTo]; null when there are none. */
fun momentsStrip(moments: List<ChatMoment>, seenUpTo: Instant?, self: OdinId?): MomentsStrip? {
    val newest = moments.maxByOrNull { it.message.created } ?: return null
    val unseen = moments.filter { it.isUnseen(seenUpTo, self) }
    val oldestUnseen = unseen.minByOrNull { it.message.created }
    return MomentsStrip(unseen.size, (oldestUnseen ?: newest).momentMessageId)
}

/** Someone else's moment the server stamped after [seenUpTo]; the sender can't set `created`. */
fun ChatMoment.isUnseen(seenUpTo: Instant?, self: OdinId?): Boolean =
    canBeUnseen(self) && (seenUpTo == null || message.created > seenUpTo)

/** Only someone else's moment is ever unseen, so only theirs moves the seen-up-to. */
fun ChatMoment.canBeUnseen(self: OdinId?): Boolean = !message.isPostedBy(self)

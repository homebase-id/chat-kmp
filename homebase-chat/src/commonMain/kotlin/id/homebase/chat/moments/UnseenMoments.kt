package id.homebase.chat.moments

import id.homebase.api.common.OdinId
import kotlin.time.Instant
import kotlin.uuid.Uuid

data class UnseenMoments(
    val unseenCount: Int,
    /** Where a tap opens the newest-first Timeline: the newest unseen moment, so the rest are below it, else the newest. */
    val openAt: Uuid,
)

/** The button for my stream [moments] against the chat's [seenUpTo]; null when there are none. */
fun unseenMoments(moments: List<ChatMoment>, seenUpTo: Instant?, self: OdinId?): UnseenMoments? {
    val newest = moments.maxByOrNull { it.message.created } ?: return null
    val unseen = moments.filter { it.isUnseen(seenUpTo, self) }
    // In the Timeline's order, which is the sender's time, not the server's.
    val newestUnseen = unseen.maxByOrNull { it.sharedAt }
    return UnseenMoments(unseen.size, (newestUnseen ?: newest).momentMessageId)
}

/** Someone else's moment the server stamped after [seenUpTo]; the sender can't set `created`. */
fun ChatMoment.isUnseen(seenUpTo: Instant?, self: OdinId?): Boolean =
    canBeUnseen(self) && (seenUpTo == null || message.created > seenUpTo)

/** Only someone else's moment is ever unseen, so only theirs moves the seen-up-to. */
fun ChatMoment.canBeUnseen(self: OdinId?): Boolean = !message.isPostedBy(self)

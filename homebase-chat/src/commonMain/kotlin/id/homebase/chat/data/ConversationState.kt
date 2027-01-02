package id.homebase.chat.data

import kotlinx.serialization.Serializable

@Serializable
enum class ConversationState {
    Active,
    Archived,
    Left,
    RejoinPending,
    Removed,
    Deleted,
    Invalid;

    /** The row stands for a conversation there is nothing to show of. */
    val isPlaceholder: Boolean get() = this == Deleted || this == Invalid

    /** A group we are not in: left, removed from, or added again and not accepted yet. */
    val hasLeft: Boolean get() = this == Left || this == RejoinPending || this == Removed
}
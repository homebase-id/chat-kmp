package id.homebase.chat.services

/** What came of getting one message, and what was sent after it, from our server, to show the chat around it. */
sealed interface AroundMessage {
    data object Shown : AroundMessage

    /** Our server has no such message in this chat either. */
    data object NotHere : AroundMessage

    /** Our server has it, among what this device should have by now: a sync is still to bring it. */
    data object NotSynced : AroundMessage

    data class NotFetched(val cause: Exception) : AroundMessage
}

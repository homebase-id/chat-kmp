package id.homebase.chat.services

/** What came of loading a chat around one message. */
sealed interface AroundMessage {
    data object Shown : AroundMessage

    /** Not on this device: deleted, or not synced yet. */
    data object NotHere : AroundMessage

    /** It is here, but not all that was sent after it, and that couldn't be fetched. */
    data class NotFilled(val cause: Exception) : AroundMessage
}

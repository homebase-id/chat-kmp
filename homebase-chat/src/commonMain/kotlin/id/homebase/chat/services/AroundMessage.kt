package id.homebase.chat.services

/** What came of getting one message, and what was sent after it, from our server, to show the chat around it. */
enum class AroundMessage {
    Shown,

    /** Our server has no such message in this chat either, or it was deleted, from before where the chat starts. */
    NotHere,

    /** Our server has it, among what this device should have by now: a sync is still to bring it. */
    NotSynced,
}

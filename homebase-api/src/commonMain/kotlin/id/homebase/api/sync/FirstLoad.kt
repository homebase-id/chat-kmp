package id.homebase.api.sync

/**
 * A first load is a session whose first sync finds the drive the chat list is made of without a cursor: a first sign-in, or a
 * database that doesn't outlive the app. The chat list and the login screen wait for [Ready], every other own drive's
 * sync too; any other session is [NotOne], where each waits as it does without this.
 */
sealed interface FirstLoad {
    /** Also before the session's first sync, which is what tells. */
    data object NotOne : FirstLoad

    data object Running : FirstLoad

    /**
     * Each drive it waited for has its [FirstLoadPart] behind it; it stays so until the sign-out, whatever syncs again.
     * [listWritten]: the list's drive wrote what its fresh start reads first, false when its round ended before that.
     */
    data class Ready(val listWritten: Boolean) : FirstLoad
}

/** What a first load waits for of one drive. [Written]: what its fresh start reads first is, and its round goes on. */
enum class FirstLoadPart { Awaited, Written, Ended }

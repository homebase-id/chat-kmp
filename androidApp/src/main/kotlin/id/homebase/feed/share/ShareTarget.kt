package id.homebase.feed.share

import id.homebase.core.share.ShareDestination
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Where the user chose to send the shared content. The picker emits one of
 * these; [ShareReceiverActivity] branches on it exactly once so the capture →
 * convert → caption steps stay shared and only the terminal dispatch diverges.
 *
 * - [Conversations] runs the chat send path ([ChatMessageSenderService]).
 * - [NewWebDrop] seeds the WebDrop share draft and hands off to `Route.WebDrop`,
 *   where the compose sheet opens with the shared files already picked.
 * - [App] stages the share for the destination and hands it to the share router.
 */
@OptIn(ExperimentalUuidApi::class)
sealed interface ShareTarget {
    data class Conversations(val ids: Set<Uuid>) : ShareTarget
    data object NewWebDrop : ShareTarget
    data class App(val destination: ShareDestination) : ShareTarget
}

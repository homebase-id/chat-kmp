package id.homebase.core.notifications

import id.homebase.core.ui.navigation.Route

/** Events emitted by NotificationService when a notification is tapped. Observed by AppNavHost. */
sealed class NotificationNavigationEvent {
    data class OpenConversation(
        val conversationId: String,
        val source: Source = Source.NotificationTap,
    ) : NotificationNavigationEvent() {
        // Notification taps wait on PendingNotificationTap (needs a messageId + drive sync).
        // Share intents have no messageId — they need direct ChatList selection so the
        // attached content reaches the conversation detail screen.
        enum class Source { NotificationTap, ShareIntent }
    }
    data class OpenUrl(val url: String) : NotificationNavigationEvent()

    /**
     * Open the contact-detail screen for [odinId] (the requester) so an incoming connection
     * request can be reviewed and accepted in-app. Emitted for a tapped owner-app
     * connection-request push, which would otherwise bounce out to the owner web console
     * (`/owner/connections`) in the browser — the app can review it itself, including the
     * add-to-circles picker on accept. The screen shows the requester's public profile with
     * Accept/Reject as long as the request is still pending.
     */
    data class OpenConnectionRequest(val odinId: String) : NotificationNavigationEvent()

    /** Open Settings > Security, at the friends' requests when [helpOthers]. */
    data class OpenSecurity(val helpOthers: Boolean) : NotificationNavigationEvent()

    /**
     * Navigate to the WebDrop screen after the user shares files into "New
     * WebDrop" from the OS share sheet: the share flow has already seeded
     * `WebDropShareFlowState`, so this event only steers the back stack there —
     * the WebDrop view model opens the composer with the seeded files on init.
     */
    data object OpenWebDropCompose : NotificationNavigationEvent()

    /** Open the post composer that a share into Feed has already seeded. */
    data class OpenPostCompose(val overCurrent: Boolean = false) : NotificationNavigationEvent()

    /** Open Filesync, whose screen asks which folder the seeded `FilesyncShareFlowState` files go to. */
    data object OpenFilesyncShare : NotificationNavigationEvent()

    /** Open Vault, whose screen asks which section the seeded `VaultShareFlowState` files go to. */
    data object OpenVaultAdd : NotificationNavigationEvent()

    /** Ask which app a share goes to, when the share names none or its app cannot take it yet. */
    data object OpenSharePicker : NotificationNavigationEvent()

    /** Open the native feed's post detail over the Feed tab; [postId] may be a post's id, globalTransitId or fileId. */
    data class OpenFeedPost(val postId: String) : NotificationNavigationEvent()

    /** Open a mini app's root screen, e.g. from a web `#filesync` link. */
    data class OpenApp(val route: Route) : NotificationNavigationEvent()
}

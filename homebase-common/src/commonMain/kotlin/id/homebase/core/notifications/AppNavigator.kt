package id.homebase.core.notifications

interface AppNavigator {
    fun navigateToConversation(
        conversationId: String,
        source: NotificationNavigationEvent.OpenConversation.Source =
            NotificationNavigationEvent.OpenConversation.Source.NotificationTap,
    )

    fun navigateToMomentCompose(overCurrent: Boolean = false)

    fun navigateToWebDropCompose()

    fun navigateToPostCompose(overCurrent: Boolean = false)

    fun navigateToFilesyncShare()

    fun navigateToVaultAdd()

    fun navigateToSharePicker()
}

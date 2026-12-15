package id.homebase.api.client.auth

import id.homebase.api.youauth.AppSession

/**
 * [own]'s sign-in once it's signed in here, else this app's, which keeps the grants until then: the same rule as
 * [id.homebase.api.youauth.AppDrives.appOf] for a drive shared until signed in. Only reads; nothing stores through it.
 */
class OwnElseChatCredentials(private val own: AppSession, private val chat: CredentialsManager) : CredentialsManager() {
    override suspend fun getActiveCredentials(): ApiCredentials? =
        (if (own.signedIn) own.credentials.getActiveCredentials() else null) ?: chat.getActiveCredentials()
}

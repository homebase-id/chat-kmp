package id.homebase.api.client.auth

import id.homebase.api.common.OdinId

/**
 * An app's own sign-in where it has one, else this app's, which keeps the grants until the app's own is set up.
 * Only reads: nothing stores or clears credentials through it.
 */
class OwnElseChatCredentials(private val own: CredentialsManager, private val chat: CredentialsManager) : CredentialsManager() {
    suspend fun ownSignedIn(): Boolean = own.hasActiveCredentials()

    override suspend fun getActiveCredentials(): ApiCredentials? = own.getActiveCredentials() ?: chat.getActiveCredentials()

    override suspend fun hasActiveCredentials(): Boolean = getActiveCredentials() != null

    override suspend fun getActiveDomain(): OdinId? = getActiveCredentials()?.domain

    override suspend fun requireActiveCredentials(): ApiCredentials =
        getActiveCredentials() ?: throw IllegalStateException("No active credentials set")

    override suspend fun requireActiveDomain(): OdinId = requireActiveCredentials().domain
}

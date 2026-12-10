package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureKeyValueStore
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.core.filesync.FilesyncProtocol

/** This device's sign-in to Filesync ([session]): only the app that owns its drive may write circles, their keys and shares on it. */
object FilesyncSession {
    val session = AppSession(FilesyncProtocol.AppSlug)

    /** Whether Filesync is signed in as the identity [app] is. */
    suspend fun signedInAs(app: CredentialsManager): Boolean =
        session.signedIn.value && app.getActiveDomain()?.let { it == session.credentials.getActiveDomain() } == true

    // Where an older version kept the sign-in.
    private const val IDENTITY = "filesync_session_identity"
    private const val TOKEN = "filesync_session_token"
    private const val SHARED_SECRET = "filesync_session_shared_secret"
    private const val APP_KEY = "filesync_session_app_key"

    internal var oldStore: KeyValueStore = SecureKeyValueStore

    /** The sign-in an older version kept, as the app's sign-ins hold it, when it was [identity]'s; its entries are removed either way. */
    fun takeOld(identity: OdinId): Map<String, AppSignIn> {
        val token = oldStore.get(TOKEN) ?: return emptyMap()
        val owner = oldStore.get(IDENTITY)
        val secret = oldStore.get(SHARED_SECRET)
        val key = oldStore.get(APP_KEY)
        listOf(IDENTITY, TOKEN, SHARED_SECRET, APP_KEY).forEach(oldStore::remove)
        if (!owner.equals(identity.domainName, ignoreCase = true) || secret == null || key == null) return emptyMap()
        return mapOf(FilesyncProtocol.AppSlug to AppSignIn(token, secret, key))
    }
}

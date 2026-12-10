package id.homebase.core.ui.screens.filesync

import id.homebase.api.common.OdinId
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureKeyValueStore
import id.homebase.api.storage.SecureRead
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.core.filesync.FilesyncProtocol

/** This device's sign-in to Filesync ([session]): only the app that owns its drive may write circles, their keys and shares on it. */
object FilesyncSession {
    val session = AppSession(FilesyncProtocol.AppSlug)

    // Where an older version kept the sign-in.
    private const val IDENTITY = "filesync_session_identity"
    private const val TOKEN = "filesync_session_token"
    private const val SHARED_SECRET = "filesync_session_shared_secret"
    private const val APP_KEY = "filesync_session_app_key"

    internal var oldStore: KeyValueStore = SecureKeyValueStore

    private val old = listOf(IDENTITY, TOKEN, SHARED_SECRET, APP_KEY)

    /** The sign-in an older version kept, as the app's sign-ins hold it; empty when it was another identity's or partial, null when there was none. */
    fun readOld(identity: OdinId): Map<String, AppSignIn>? {
        val token = when (val read = oldStore.read(TOKEN)) {
            // Not now: the start doesn't settle on "none" and tries again.
            is SecureRead.Unavailable -> throw read.cause
            is SecureRead.Found -> read.value
            SecureRead.Missing -> return null
        }
        val secret = oldStore.get(SHARED_SECRET)
        val key = oldStore.get(APP_KEY)
        if (!oldStore.get(IDENTITY).equals(identity.domainName, ignoreCase = true) || secret == null || key == null) return emptyMap()
        return mapOf(FilesyncProtocol.AppSlug to AppSignIn(token, secret, key))
    }

    fun removeOld() = old.forEach(oldStore::remove)
}

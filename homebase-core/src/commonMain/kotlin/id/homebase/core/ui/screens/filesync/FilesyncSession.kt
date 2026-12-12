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
        val token = readOldEntry(TOKEN) ?: return null
        val secret = readOldEntry(SHARED_SECRET)
        val key = readOldEntry(APP_KEY)
        if (!readOldEntry(IDENTITY).equals(identity.domainName, ignoreCase = true) || secret == null || key == null) return emptyMap()
        return mapOf(FilesyncProtocol.AppSlug to AppSignIn(token, secret, key))
    }

    // Not now: the start doesn't settle on "none" or "partial", and tries again.
    private fun readOldEntry(key: String): String? = when (val read = oldStore.read(key)) {
        is SecureRead.Unavailable -> throw read.cause
        is SecureRead.Found -> read.value
        SecureRead.Missing -> null
    }

    fun removeOld() = old.forEach(oldStore::remove)
}

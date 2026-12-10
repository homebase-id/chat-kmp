package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.storage.SecureStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

/**
 * Another app this one acts for, named by [clientId] (its slug) in a sign-in's `also_apps`: its own token, shared secret
 * and zero-knowledge key, kept apart from this app's own sign-in and from every other app's. Only the app that owns a
 * drive and its circles may write their keys and shares, so those calls go out on this app's token.
 */
class AppSession(val clientId: String) {

    /** Where the sign-in is kept between runs, one entry per app; tests keep it in memory. */
    interface Store {
        fun get(key: String): String?
        fun put(key: String, value: String)
        fun remove(key: String)
    }

    var store: Store = object : Store {
        override fun get(key: String) = SecureStorage.get(key)
        override fun put(key: String, value: String) = SecureStorage.put(key, value)
        override fun remove(key: String) = SecureStorage.remove(key)
    }

    private val key = "app_session_$clientId"

    /** This app's token, for the providers that write as it. */
    val credentials = CredentialsManager()

    private val _signedIn = MutableStateFlow(false)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    /** Why the last sign-in brought no token for this app (a `YouAuthAppError`), null when it did or none asked yet. */
    private val _refused = MutableStateFlow<String?>(null)
    val refused: StateFlow<String?> = _refused.asStateFlow()

    /** This app's own zero-knowledge key (AppZkK), which locks its circles' keys. */
    var appKey: ByteArray? = null
        private set

    /** Loads the stored sign-in when it is [identity]'s; one of another identity is forgotten. */
    suspend fun restore(identity: OdinId): Boolean {
        if (_signedIn.value) return true
        val stored = store.get(key)?.let { runCatching { json.decodeFromString(Stored.serializer(), it) }.getOrNull() } ?: return false
        if (!stored.identity.equals(identity.domainName, ignoreCase = true)) {
            forget()
            return false
        }
        use(ApiCredentials.create(identity, stored.token, SecureByteArray(Base64.decode(stored.sharedSecret))), Base64.decode(stored.appKey))
        return true
    }

    /** Keeps a sign-in's token for this app, in one entry so a token is never stored without its key. */
    suspend fun save(result: AuthResult) {
        val appKey = checkNotNull(result.zkAppKey) { "$clientId's sign-in brought no app key" }
        store.put(key, json.encodeToString(Stored.serializer(), Stored(result.identity.domainName, result.clientAuthToken, result.sharedSecret, Base64.encode(appKey))))
        use(ApiCredentials.create(result.identity, result.clientAuthToken, SecureByteArray(Base64.decode(result.sharedSecret))), appKey)
    }

    /** A sign-in brought no token for this app. A failure on the server keeps the token it had, which may still work. */
    suspend fun refuse(error: String) {
        Logger.w(tag = TAG) { "$clientId: no token from the sign-in ($error)" }
        if (error != YouAuthAppError.SERVER_ERROR) forget()
        _refused.value = error
    }

    suspend fun use(credentials: ApiCredentials, key: ByteArray) {
        this.credentials.setActiveCredentials(credentials)
        appKey = key
        _refused.value = null
        _signedIn.value = true
    }

    suspend fun forget() {
        store.remove(key)
        credentials.removeAllCredentials()
        appKey = null
        _signedIn.value = false
    }

    @Serializable
    private data class Stored(val identity: String, val token: String, val sharedSecret: String, val appKey: String)

    private companion object {
        const val TAG = "AppSession"
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** Why a sign-in brought no token for one of its `also_apps` (odin-core `YouAuthDefaults`). */
object YouAuthAppError {
    /** Not installed on the identity, or uninstalled. */
    const val NOT_REGISTERED = "app-not-registered"

    /** The owner revoked the app. */
    const val REVOKED = "app-revoked"

    /** The browser couldn't give the app its zero-knowledge key. */
    const val ZK_APP_KEY_MISSING = "zk-app-key-missing"

    /** Anything else went wrong for this app alone. */
    const val SERVER_ERROR = "server-error"
}

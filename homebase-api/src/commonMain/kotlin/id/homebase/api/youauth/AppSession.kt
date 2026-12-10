package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureKeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

/**
 * Another app this one acts for, named by [clientId] in a sign-in's `also_apps`, with its own token, shared secret and
 * zero-knowledge key. Only the app that owns a drive and its circles may write their keys and shares.
 */
class AppSession(val clientId: String) {
    var store: KeyValueStore = SecureKeyValueStore

    private val key = "app_session_$clientId"

    val credentials = CredentialsManager()

    private val _signedIn = MutableStateFlow(false)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    /** Locks this app's circles' keys. */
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
        use(ApiCredentials.create(identity, stored.token, SecureByteArray(stored.sharedSecret)), Base64.decode(stored.appKey))
        return true
    }

    suspend fun save(result: AuthResult) {
        val appKey = checkNotNull(result.zkAppKey) { "$clientId's sign-in brought no app key" }
        // One entry, so a token is never stored without its key.
        store.put(key, json.encodeToString(Stored.serializer(), Stored(result.identity.domainName, result.clientAuthToken, result.sharedSecret, Base64.encode(appKey))))
        use(ApiCredentials.create(result.identity, result.clientAuthToken, SecureByteArray(result.sharedSecret)), appKey)
    }

    /** A sign-in brought no token for this app. A failure on the server keeps the token it had, which may still work. */
    suspend fun refuse(error: String) {
        Logger.w(tag = TAG) { "$clientId: no token from the sign-in ($error)" }
        if (error != YouAuthAppError.SERVER_ERROR) forget()
    }

    suspend fun use(credentials: ApiCredentials, key: ByteArray) {
        this.credentials.setActiveCredentials(credentials)
        appKey = key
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

/** Why a sign-in brought no token for one of its `also_apps`. */
object YouAuthAppError {
    const val REVOKED = "app-revoked"
    const val ZK_APP_KEY_MISSING = "zk-app-key-missing"
    const val SERVER_ERROR = "server-error"
}

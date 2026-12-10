package id.homebase.api.youauth

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.storage.KeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

/** The other apps' sign-ins the app's own sign-in brought, kept and replaced as one. Apps by their lowercase slug. */
@Serializable
data class AppSignIns(val identity: String, val apps: Map<String, AppSignIn> = emptyMap())

@Serializable
data class AppSignIn(val token: String, val sharedSecret: String, val appKey: String) {
    fun credentials(identity: OdinId) = ApiCredentials.create(identity, token, SecureByteArray(sharedSecret))
}

/** What [answers] make of these sign-ins for [identity]: a new token replaces an app's; a revoked or uninstalled app's goes; any other error keeps it. */
fun AppSignIns?.after(identity: OdinId, answers: List<AppAuthResult>): AppSignIns {
    val apps = this?.takeIf { it.identity.equals(identity.domainName, ignoreCase = true) }?.apps.orEmpty().toMutableMap()
    answers.forEach { answer ->
        val app = answer.clientId.lowercase()
        val signIn = answer.result
        val appKey = signIn?.zkAppKey
        when {
            appKey != null -> apps[app] = AppSignIn(signIn.clientAuthToken, signIn.sharedSecret, Base64.encode(appKey))
            answer.error == YouAuthAppError.REVOKED || answer.error == YouAuthAppError.NOT_REGISTERED -> apps.remove(app)
        }
    }
    return AppSignIns(identity.domainName, apps)
}

/** The tokens [old] held that [new] doesn't: each to delete on the server. */
fun goneSignIns(old: AppSignIns?, new: AppSignIns?): List<ApiCredentials> {
    old ?: return emptyList()
    val kept = new?.takeIf { it.identity.equals(old.identity, ignoreCase = true) }?.apps.orEmpty()
    return old.apps.filter { (app, signIn) -> kept[app]?.token != signIn.token }.values.map { it.credentials(OdinId(old.identity)) }
}

internal class AppSignInStore(private val store: KeyValueStore) {
    fun load(): AppSignIns? = store.get(KEY)?.let { runCatching { json.decodeFromString(AppSignIns.serializer(), it) }.getOrNull() }

    fun save(signIns: AppSignIns) = store.put(KEY, json.encodeToString(AppSignIns.serializer(), signIns))

    fun clear() = store.remove(KEY)

    private companion object {
        const val KEY = "app_sign_ins"
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** Another app this one acts for, as the app's own sign-in last left it; only that sign-in sets it. Only the app owning a drive may write its circles' keys and shares. */
class AppSession(val clientId: String) {
    val credentials = CredentialsManager()

    private val _signedIn = MutableStateFlow(false)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    /** Locks this app's circles' keys. */
    var appKey: ByteArray? = null
        private set

    suspend fun show(identity: OdinId?, signIn: AppSignIn?) {
        if (identity == null || signIn == null) {
            credentials.removeAllCredentials()
            appKey = null
            _signedIn.value = false
            return
        }
        credentials.setActiveCredentials(signIn.credentials(identity))
        appKey = Base64.decode(signIn.appKey)
        _signedIn.value = true
    }

    /** The server refused this app's token: signed out here until a sign-in brings a new one. */
    suspend fun refused() = show(null, null)
}

/** Why a sign-in brought no token for one of its `also_apps`. */
object YouAuthAppError {
    const val NOT_REGISTERED = "app-not-registered"
    const val REVOKED = "app-revoked"
    const val ZK_APP_KEY_MISSING = "zk-app-key-missing"
    const val SERVER_ERROR = "server-error"
}

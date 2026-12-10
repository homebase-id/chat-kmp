package id.homebase.api.youauth

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.storage.KeyValueStore
import kotlin.concurrent.Volatile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

/** The other apps' sign-ins the app's own sign-in brought, kept and replaced as one. Apps by their lowercase slug. */
@Serializable
data class AppSignIns(val identity: OdinId, val apps: Map<String, AppSignIn> = emptyMap())

@Serializable
data class AppSignIn(val token: String, val sharedSecret: String, val appKey: String) {
    fun credentials(identity: OdinId) = ApiCredentials.create(identity, token, SecureByteArray(sharedSecret))
}

/** An error keeps the app's token, unless the app is gone. */
fun AppSignIns?.after(identity: OdinId, answers: List<AppAuthResult>): AppSignIns {
    val apps = this?.takeIf { it.identity == identity }?.apps.orEmpty().toMutableMap()
    answers.forEach { answer ->
        val app = answer.clientId.lowercase()
        when {
            answer.signIn != null -> apps[app] = answer.signIn
            answer.error == YouAuthAppError.REVOKED || answer.error == YouAuthAppError.NOT_REGISTERED -> apps.remove(app)
        }
    }
    return AppSignIns(identity, apps)
}

/** The tokens [old] held that [new] doesn't: each to delete on the server. */
fun goneSignIns(old: AppSignIns?, new: AppSignIns?): List<ApiCredentials> {
    old ?: return emptyList()
    val kept = new?.takeIf { it.identity == old.identity }?.apps.orEmpty()
    return old.apps.filter { (app, signIn) -> kept[app]?.token != signIn.token }.values.map { it.credentials(old.identity) }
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

/** Another app this one acts for, as the app's own sign-in last left it. Only the app owning a drive may write its circles' keys and shares. */
class AppSession(val clientId: String) {
    val credentials = CredentialsManager()

    /** Locks this app's circles' keys. */
    @Volatile
    var appKey: ByteArray? = null
        private set

    val signedIn: Boolean get() = appKey != null

    // Set by the sign-in, which alone changes what's stored.
    internal var dropStored: (suspend () -> Unit)? = null

    suspend fun show(signIns: AppSignIns?) {
        val signIn = signIns?.apps?.get(clientId.lowercase())
        // signedIn turns false before the credentials go, and true only once they're there.
        if (signIn == null) {
            appKey = null
            credentials.removeAllCredentials()
            return
        }
        credentials.setActiveCredentials(signIn.credentials(signIns.identity))
        appKey = Base64.decode(signIn.appKey)
    }

    /** The server refused this app's token: gone until a sign-in brings a new one. */
    suspend fun refused() {
        dropStored?.invoke() ?: show(null)
    }
}

/** Why a sign-in brought no token for one of its `also_apps`. */
object YouAuthAppError {
    const val NOT_REGISTERED = "app-not-registered"
    const val REVOKED = "app-revoked"
    const val ZK_APP_KEY_MISSING = "zk-app-key-missing"
    const val SERVER_ERROR = "server-error"
}

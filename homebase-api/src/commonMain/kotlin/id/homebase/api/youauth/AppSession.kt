package id.homebase.api.youauth

import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64

/** The other apps' sign-ins the app's own sign-in brought, kept and replaced as one. Apps by their lowercase slug. */
@Serializable
data class AppSignIns(
    val identity: OdinId,
    val apps: Map<String, AppSignIn> = emptyMap(),
    // The server said these aren't installed: a sign-in again can't bring them, only their setup.
    val notInstalled: Set<String> = emptySet(),
)

@Serializable
data class AppSignIn(val token: String, val sharedSecret: String, val appKey: String) {
    fun credentials(identity: OdinId) = ApiCredentials.create(identity, token, SecureByteArray(sharedSecret))
}

/** An error keeps the app's token, unless the app is gone. */
fun AppSignIns?.after(identity: OdinId, answers: List<AppAuthResult>): AppSignIns {
    val kept = this?.takeIf { it.identity == identity }
    val apps = kept?.apps.orEmpty().toMutableMap()
    val notInstalled = kept?.notInstalled.orEmpty().toMutableSet()
    answers.forEach { answer ->
        val app = answer.clientId.lowercase()
        when {
            answer.signIn != null -> {
                apps[app] = answer.signIn
                notInstalled.remove(app)
            }
            answer.error == YouAuthAppError.REVOKED || answer.error == YouAuthAppError.NOT_REGISTERED -> {
                apps.remove(app)
                notInstalled.add(app)
            }
        }
    }
    return AppSignIns(identity, apps, notInstalled)
}

/** The tokens [old] held that [new] doesn't: each to delete on the server. */
fun goneSignIns(old: AppSignIns?, new: AppSignIns?): List<ApiCredentials> {
    old ?: return emptyList()
    val kept = new?.takeIf { it.identity == old.identity }?.apps.orEmpty()
    return old.apps.filter { (app, signIn) -> kept[app]?.token != signIn.token }.values.map { it.credentials(old.identity) }
}

/** Another app this one acts for, as the app's own sign-in last left it. Only the app owning a drive may write its circles' keys and shares. */
class AppSession(val app: HomebaseApp) {
    val credentials = CredentialsManager()

    /** Locks this app's circles' keys. */
    @Volatile
    var appKey: ByteArray? = null
        private set

    val signedIn: Boolean get() = appKey != null

    private val _signIn = MutableStateFlow<String?>(null)

    /** The token of the sign-in in use, null when none: set only once the sign-in is whole, credentials and key both. */
    val signIn: StateFlow<String?> = _signIn.asStateFlow()

    private val _notInstalled = MutableStateFlow(false)

    /** The last sign-in heard from the server that this app isn't installed: its setup, not a sign-in again, brings it. */
    val notInstalled: StateFlow<Boolean> = _notInstalled.asStateFlow()

    private val _loaded = MutableStateFlow(false)

    /** Whether what's stored has been read: a start with a locked keychain hasn't, which isn't being signed out. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    // Set by the sign-in's keeper, which alone changes what's stored.
    internal var dropStored: (suspend (refusedToken: String) -> Unit)? = null
    internal var loadAgain: (suspend () -> Unit)? = null

    /** [signedIn], after loading again a sign-in the start couldn't read yet. */
    suspend fun ready(): Boolean {
        if (!signedIn) loadAgain?.invoke()
        return signedIn
    }

    suspend fun show(signIns: AppSignIns?) {
        val signIn = signIns?.apps?.get(app.slug.lowercase())
        val notInstalled = signIns?.notInstalled?.contains(app.slug.lowercase()) == true
        // signedIn turns false before the credentials go, and true only once they're there. Not installed changes on
        // the side where the token is still there, so no one sees "signed out but installed" in between.
        if (signIn == null) {
            _notInstalled.value = notInstalled
            appKey = null
            credentials.removeAllCredentials()
            _signIn.value = null
        } else {
            credentials.setActiveCredentials(signIn.credentials(signIns.identity))
            appKey = Base64.decode(signIn.appKey)
            _signIn.value = signIn.token
            _notInstalled.value = notInstalled
        }
        _loaded.value = true
    }

    /** The server refused [token]: gone until a sign-in brings a new one. False when [token] is no longer this app's. */
    suspend fun refused(token: ApiCredentials?): Boolean {
        val refused = token?.clientAccessToken ?: return false
        if (credentials.getActiveCredentials()?.clientAccessToken != refused) return false
        show(null)
        dropStored?.invoke(refused)
        return true
    }
}

/** Signs the app out when [probe], a request on its own token, gets a 401; true when it did. Any other failure is thrown. */
suspend fun AppSession.signOutIfRefused(probe: suspend () -> Unit): Boolean {
    val probed = credentials.getActiveCredentials()
    return try {
        probe()
        false
    } catch (e: UnauthorizedException) {
        refused(probed)
    }
}

/** Why a sign-in brought no token for one of its `also_apps`. */
object YouAuthAppError {
    const val NOT_REGISTERED = "app-not-registered"
    const val REVOKED = "app-revoked"
    const val ZK_APP_KEY_MISSING = "zk-app-key-missing"
    const val SERVER_ERROR = "server-error"
}

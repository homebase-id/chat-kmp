package id.homebase.api.youauth

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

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

    /** The sign-in on which the user turned down the app's permission request, for every screen of the app. */
    val declinedOn = MutableStateFlow<String?>(null)

    private val _needsSetUp = MutableStateFlow(false)

    /** No sign-in, once what's stored was read: a start with a locked keychain hasn't read it, which isn't signed out. */
    val needsSetUp: StateFlow<Boolean> = _needsSetUp.asStateFlow()

    // Set by the sign-in's keeper, which alone changes what's stored.
    internal var dropStored: (suspend (refusedToken: String) -> Unit)? = null
    internal var loadAgain: (suspend () -> Unit)? = null

    /** [signedIn], after loading again a sign-in the start couldn't read yet. */
    suspend fun ready(): Boolean {
        if (!signedIn) loadAgain?.invoke()
        return signedIn
    }

    /** The sign-in's credentials once [ready]; null while the app isn't signed in here. */
    suspend fun readyCredentials(): ApiCredentials? = if (ready()) credentials.getActiveCredentials() else null

    suspend fun show(signIns: AppSignIns?) = showing.withLock { show(signIns, read = true) }

    /** Signed out of the whole app: nothing is read any more, so nothing needs setting up either. */
    suspend fun forget() = showing.withLock { show(null, read = false) }

    // A refusal checks and drops under it, so a sign-out between can't be undone.
    private val showing = Mutex()

    private suspend fun show(signIns: AppSignIns?, read: Boolean) {
        val signIn = signIns?.apps?.get(app.slug.lowercase())
        // signedIn turns false before the credentials go, and true only once they're there.
        if (signIn == null) {
            appKey = null
            credentials.removeAllCredentials()
            _signIn.value = null
        } else {
            credentials.setActiveCredentials(signIn.credentials(signIns.identity))
            appKey = Base64.decode(signIn.appKey)
            _signIn.value = signIn.token
        }
        _needsSetUp.value = read && signIn == null
    }

    /** The server refused [token]: gone until a sign-in brings a new one. False when [token] is no longer this app's. */
    suspend fun refused(token: ApiCredentials?): Boolean {
        val refused = token?.clientAccessToken ?: return false
        showing.withLock {
            if (credentials.getActiveCredentials()?.clientAccessToken != refused) return false
            show(null, read = true)
        }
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

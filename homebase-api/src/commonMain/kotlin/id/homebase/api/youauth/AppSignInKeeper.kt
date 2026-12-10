package id.homebase.api.youauth

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.OdinId
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureRead
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * The other apps' sign-ins: loaded at start, replaced after a sign-in, cleared at sign-out, and one app dropped when the
 * server refuses its token. Nothing else changes them, and these one at a time.
 */
class AppSignInKeeper(
    private val apps: List<AppSession>,
    private val store: KeyValueStore,
    // An older version's sign-ins for an identity, null when it kept none; removed only once they're kept here.
    private val readOld: (OdinId) -> Map<String, AppSignIn>?,
    private val removeOld: () -> Unit,
    private val deleteLater: (ApiCredentials) -> Unit,
) {
    private val lock = Mutex()
    private var identity: OdinId? = null
    private var loaded = false

    init {
        apps.forEach { app ->
            app.dropStored = { drop(app) }
            app.loadAgain = { loadAgain() }
        }
    }

    suspend fun load(identity: OdinId) = lock.withLock {
        this.identity = identity
        loadLocked(identity)
    }

    private suspend fun loadAgain() = lock.withLock { if (!loaded) identity?.let { loadLocked(it) } }

    private suspend fun loadLocked(identity: OdinId) {
        val stored = when (val read = store.read(KEY)) {
            // A locked keychain: read again when an app's sign-in is next asked for, never overwritten.
            is SecureRead.Unavailable -> return
            is SecureRead.Found -> decode(read.value)
            SecureRead.Missing -> null
        }
        if (stored != null && stored.identity != identity) goneSignIns(stored, null).forEach(deleteLater)
        val signIns = stored?.takeIf { it.identity == identity } ?: run {
            val old = readOld(identity)
            // Saved even when empty, so the next start reads one entry.
            AppSignIns(identity, old.orEmpty()).also {
                save(it)
                if (old != null) removeOld()
            }
        }
        show(signIns)
        loaded = true
    }

    suspend fun replace(identity: OdinId, answers: List<AppAuthResult>) = lock.withLock {
        val old = readNow()
        val new = old.after(identity, answers)
        if (new != old) save(new)
        show(new)
        this.identity = identity
        loaded = true
        goneSignIns(old, new).forEach(deleteLater)
    }

    suspend fun clear(deleteOnServer: Boolean) = lock.withLock {
        val old = readNow()
        show(null)
        store.remove(KEY)
        identity = null
        loaded = false
        if (deleteOnServer) goneSignIns(old, null).forEach(deleteLater)
    }

    private suspend fun drop(app: AppSession) = lock.withLock {
        val old = readNow() ?: return@withLock app.show(null)
        val new = old.copy(apps = old.apps - app.clientId.lowercase())
        save(new)
        app.show(new)
    }

    private fun readNow(): AppSignIns? = (store.read(KEY) as? SecureRead.Found)?.let { decode(it.value) }

    private fun decode(value: String): AppSignIns? = runCatching { json.decodeFromString(AppSignIns.serializer(), value) }.getOrNull()

    private fun save(signIns: AppSignIns) = store.put(KEY, json.encodeToString(AppSignIns.serializer(), signIns))

    private suspend fun show(signIns: AppSignIns?) {
        apps.forEach { app -> stepOrLog("show ${app.clientId}") { app.show(signIns) } }
    }

    private companion object {
        const val KEY = "app_sign_ins"
        val json = Json { ignoreUnknownKeys = true }
    }
}

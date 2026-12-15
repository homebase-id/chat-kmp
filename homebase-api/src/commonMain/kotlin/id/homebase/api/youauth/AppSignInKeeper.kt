package id.homebase.api.youauth

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.OdinId
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureRead
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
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
            app.dropStored = { refused -> stepOrLog("drop ${app.app.slug}") { drop(app, refused) } }
            app.loadAgain = { stepOrLog("load the other apps' sign-ins again") { loadAgain() } }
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
        val signIns = stored?.takeIf { it.identity == identity } ?: run {
            val old = readOld(identity)
            // Saved even when empty, so the next start reads one entry.
            AppSignIns(identity, old.orEmpty()).also {
                save(it)
                if (old != null) removeOld()
                // Another identity's, left by a sign-out that didn't finish.
                goneSignIns(stored, null).forEach(deleteLater)
            }
        }
        show(signIns)
        loaded = true
    }

    /** Never throws: when the snapshot can't be read or written, it stays as it was and the answers' tokens are deleted. */
    suspend fun replace(identity: OdinId, answers: List<AppAuthResult>) = lock.withLock {
        try {
            val old = readNow()
            val new = old.after(identity, answers)
            if (new != old) save(new)
            show(new)
            this.identity = identity
            loaded = true
            goneSignIns(old, new).forEach(deleteLater)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "The other apps' sign-ins weren't kept" }
            answers.mapNotNull { it.signIn }.forEach { deleteLater(it.credentials(identity)) }
        }
    }

    // What can't be read can't be deleted on the server; it's forgotten all the same.
    suspend fun clear(deleteOnServer: Boolean) = lock.withLock {
        val old = runCatching { readNow() }.getOrNull()
        apps.forEach { app -> stepOrLog("forget ${app.app.slug}") { app.forget() } }
        identity = null
        loaded = false
        store.remove(KEY)
        if (deleteOnServer) goneSignIns(old, null).forEach(deleteLater)
    }

    // Only the token the server refused: a sign-in may have brought a new one since.
    private suspend fun drop(app: AppSession, refused: String) = lock.withLock {
        val old = readNow() ?: return@withLock
        val name = app.app.slug.lowercase()
        if (old.apps[name]?.token != refused) return@withLock
        save(old.copy(apps = old.apps - name))
    }

    // Throws when it can't be read now, so nothing is written over it.
    private fun readNow(): AppSignIns? = when (val read = store.read(KEY)) {
        is SecureRead.Unavailable -> throw read.cause
        is SecureRead.Found -> decode(read.value)
        SecureRead.Missing -> null
    }

    private fun decode(value: String): AppSignIns? = runCatching { json.decodeFromString(AppSignIns.serializer(), value) }.getOrNull()

    private fun save(signIns: AppSignIns) = store.put(KEY, json.encodeToString(AppSignIns.serializer(), signIns))

    private suspend fun show(signIns: AppSignIns?) {
        apps.forEach { app -> stepOrLog("show ${app.app.slug}") { app.show(signIns) } }
    }

    private companion object {
        const val TAG = "AppSignInKeeper"
        const val KEY = "app_sign_ins"
        val json = Json { ignoreUnknownKeys = true }
    }
}

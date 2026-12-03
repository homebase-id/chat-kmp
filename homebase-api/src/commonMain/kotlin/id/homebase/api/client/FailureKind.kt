package id.homebase.api.client

import id.homebase.api.client.drives.isMissingDriveKey
import id.homebase.api.client.drives.upload.VALIDATION_MESSAGE_PREFIX

/** What a failure is, by who can fix it: the one place a cause is read from an exception. */
enum class FailureKind {
    /** Offline, a timeout, DNS: it clears up by itself. */
    Network,
    /** A 5xx, a 408 or a 429, or a peer owner's server down: it clears up by itself. */
    Server,
    /** A 401: only a sign-in again fixes it. */
    SessionExpired,
    /** A 403: only granting the access again fixes it. */
    PermissionDenied,
    /** A zero-knowledge drive this device holds no key for: only a sign-in again fixes it. */
    NoDriveKey,
    /** The identity's storage on the server is full (a 507). */
    StorageFull,
    /** The local database couldn't be written: the user frees space. Never read from an exception. */
    LocalDatabase,
    Other;

    val clearsUpByItself: Boolean get() = this == Network || this == Server

    companion object {
        internal val remoteServerDown = setOf(
            OdinClientErrorCode.RemoteServerReturnedInternalServerError,
            OdinClientErrorCode.RemoteServerReturnedUnavailable,
            OdinClientErrorCode.RemoteServerOfflineOrUnavailable,
        )

        fun of(e: Throwable): FailureKind = when {
            e.isMissingDriveKey() -> NoDriveKey
            e.isUnauthorized() -> SessionExpired
            e.isRecoverablePermissionFailure() -> PermissionDenied
            e.isStorageFull() -> StorageFull
            e.isTransientNetworkFailure() -> Network
            e.causes().any { it is ServerException && (it.status >= 500 || it.status == 408 || it.status == 429) } -> Server
            // Over peer, our host answers 400 for the owner's server being down.
            e.causes().any { it is ClientException && it.errorCode in remoteServerDown } -> Server
            else -> Other
        }
    }
}

/** [this] and its causes, each once: a cause chain can loop. */
fun Throwable.causes(): Sequence<Throwable> = sequence {
    val seen = HashSet<Throwable>()
    var cur: Throwable? = this@causes
    while (cur != null && seen.add(cur)) {
        yield(cur)
        cur = cur.cause
    }
}

/**
 * The server's own words for [this] failure (UI_BEHAVIORS.md §3), if it gave any: a client error's title. Not a 5xx's
 * ("Internal Server Error", or an exception's text), nor a peer's down server passed on as a 400; not a 403's, which
 * names grants and keys (§2); not a lost connection's or the app's own (an upload's validation).
 */
fun Throwable.serverReason(): String? = causes().firstNotNullOfOrNull { e ->
    (e as? ClientException)?.takeIf { it.errorCode !in FailureKind.remoteServerDown }?.problem?.title
        ?.takeIf { it.isNotBlank() && !it.startsWith(VALIDATION_MESSAGE_PREFIX) }
}

data class ServerAnswer(val status: Int, val errorCode: String?, val correlationId: String?)

/** Whether [this] failed on the connection, at any point of the exchange, not on the device. */
fun Throwable.lostConnection(): Boolean = causes().any { it is NetworkException || it is UploadStalledException }

/** Null when no HTTP answer came (status 0), or the app refused the upload itself before sending it. */
fun Throwable.serverAnswer(): ServerAnswer? = causes().firstNotNullOfOrNull { e ->
    (e as? OdinApiException)?.takeIf { it.status > 0 && it.problem?.title?.startsWith(VALIDATION_MESSAGE_PREFIX) != true }
        ?.let { ServerAnswer(it.status, it.problem?.errorCode(), it.correlationId ?: it.problem?.correlationId()) }
}

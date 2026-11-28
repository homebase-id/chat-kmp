package id.homebase.api.client

import id.homebase.api.client.drives.isMissingDriveKey

/** What a failure is, by who can fix it: the one place a cause is read from an exception. */
enum class FailureKind {
    /** Offline, a timeout, DNS: it clears up by itself. */
    Network,
    /** A 5xx, a 408 or a 429: it clears up by itself. */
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
        fun of(e: Throwable): FailureKind = when {
            e.isMissingDriveKey() -> NoDriveKey
            e.isUnauthorized() -> SessionExpired
            e.isRecoverablePermissionFailure() -> PermissionDenied
            e.isStorageFull() -> StorageFull
            e.isTransientNetworkFailure() -> Network
            e is ServerException && (e.status >= 500 || e.status == 408 || e.status == 429) -> Server
            else -> Other
        }
    }
}

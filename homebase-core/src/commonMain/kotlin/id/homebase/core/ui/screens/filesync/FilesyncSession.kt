package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.core.config.filesyncAppRegistration
import id.homebase.core.filesync.FilesyncProtocol

/** This device's sign-in to Filesync ([session]): only the app that owns its drive may write circles, their keys and shares on it. */
object FilesyncSession {
    val session = AppSession(FilesyncProtocol.AppSlug)

    // Where an older version kept the sign-in: dropped, and the next sign-in brings a new one.
    private const val OLD_TOKEN = "filesync_session_token"
    private val old = listOf("filesync_session_identity", OLD_TOKEN, "filesync_session_shared_secret", "filesync_session_app_key")
    private var oldChecked = false

    /** [restore]s the identity [app] is signed in as; whether Filesync is signed in now. */
    suspend fun restoreFor(app: CredentialsManager): Boolean =
        app.getActiveCredentials()?.domain?.let { restore(it) } ?: false

    suspend fun restore(identity: OdinId): Boolean {
        if (!oldChecked) {
            oldChecked = true
            runCatching { if (session.store.get(OLD_TOKEN) != null) old.forEach(session.store::remove) }
        }
        return session.restore(identity)
    }

    suspend fun forget() {
        oldChecked = false
        session.forget()
    }

    /** The browser URL that signs [identity] in to Filesync alone; [onDone] hears whether it worked. */
    suspend fun signInUrl(flow: YouAuthFlowManager, identity: OdinId, onDone: suspend (Boolean) -> Unit): String =
        flow.authorize(
            identity = identity,
            appId = filesyncAppRegistration.appId,
            appName = filesyncAppRegistration.name,
            appSlug = FilesyncProtocol.AppSlug,
            drives = filesyncAppRegistration.drives,
            permissions = filesyncAppRegistration.permissions,
            otherApp = { result -> onDone(result.mapCatching { session.save(it) }.isSuccess) },
        )
}

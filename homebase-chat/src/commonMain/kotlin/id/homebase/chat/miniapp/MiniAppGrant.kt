package id.homebase.chat.miniapp

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.readMissingPermissions
import id.homebase.api.youauth.SecurityContextProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map

/** An app's grant on its own sign-in, read against [config]; the owner console's answers come back on [eventBus]. */
class MiniAppGrant(
    private val securityContext: SecurityContextProvider,
    private val credentials: CredentialsManager,
    private val eventBus: EventBus,
    val config: PermissionExtensionConfig,
    // The own server's connection only: a peer's coming back says nothing about the check's.
    online: StateFlow<Boolean> = MutableStateFlow(false),
) {
    /** The verdict on the sign-in in use; null without one, or when it changed during the check. Throws when the server can't say. */
    suspend fun check(): PermissionCheckResult? {
        val active = credentials.getActiveCredentials() ?: return null
        val verdict = securityContext.readMissingPermissions(active.domain, config)
        return verdict.takeIf { credentials.getActiveCredentials()?.clientAccessToken == active.clientAccessToken }
    }

    // Another mini-app's answer isn't ours; an untagged return (an older URL) is everyone's.
    private fun answersMe(requester: String?) = requester == null || requester == config.requester

    /** Back from the owner console with an answer. */
    val returned: Flow<Unit> = eventBus.events.filterIsInstance<BackendEvent.PermissionsExtensionReturned>().filter { answersMe(it.requester) }.map { }

    /** No, in the owner console. */
    val cancelled: Flow<Unit> = eventBus.events.filterIsInstance<BackendEvent.PermissionsExtensionCanceled>().filter { answersMe(it.requester) }.map { }

    /** A call on this app's own sign-in was refused: its grant may lack something. Another app's never counts. */
    val refusals: Flow<Unit> = eventBus.events.filterIsInstance<BackendEvent.PermissionRefused>()
        .filter { it.token == credentials.getActiveCredentials()?.clientAccessToken }.map { }

    /** A drive 403'd: the grant may have changed. */
    val authorizationFailures: Flow<Unit> = eventBus.events.filterIsInstance<BackendEvent.DriveAuthorizationFailed>().map { }

    val reconnected: Flow<Unit> = online.drop(1).filter { it }.map { }
}

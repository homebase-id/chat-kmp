package id.homebase.core.notifications

import co.touchlab.kermit.Logger
import id.homebase.core.util.HostOs
import id.homebase.core.util.hostOs
import io.github.kdroidfilter.nucleus.notification.AuthorizationOption
import io.github.kdroidfilter.nucleus.notification.AuthorizationStatus
import io.github.kdroidfilter.nucleus.notification.NotificationCenter
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** UNUserNotificationCenter drops every notification until the user has authorised the bundle. */
internal object MacNotificationAuthorization {

    private val applies: Boolean = hostOs == HostOs.Mac && !isMacOsRunningUnbundled()

    /** Prompts only while undecided; afterwards macOS answers with the stored decision. */
    suspend fun request(): Boolean {
        if (!applies) return true
        // Nucleus's first call dispatch_syncs onto the AppKit thread, which may itself be waiting on the EDT.
        return withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { cont ->
                NotificationCenter.requestAuthorization(
                    setOf(AuthorizationOption.ALERT, AuthorizationOption.SOUND, AuthorizationOption.BADGE),
                ) { granted, error ->
                    Logger.i(tag = "MacNotificationAuthorization") {
                        "authorization granted=$granted${error?.let { " error=$it" }.orEmpty()}"
                    }
                    cont.resume(granted)
                }
            }
        }
    }

    suspend fun isGranted(): Boolean {
        if (!applies) return true
        return suspendCancellableCoroutine { cont ->
            NotificationCenter.getNotificationSettings { settings ->
                val status = settings.authorizationStatus
                cont.resume(status == AuthorizationStatus.AUTHORIZED || status == AuthorizationStatus.PROVISIONAL)
            }
        }
    }
}

package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlin.time.Duration

/** How shared app code reaches backup: a failure in backup stops here, so it can't take startup, push handling or logout down with it. */
class PhotoBackupEntry(controller: () -> PhotoBackupController) {
    private val controller by lazy(controller)

    fun onProcessStart() = guarded { it.onProcessStart() }

    fun onAppForeground(runAfter: Duration = Duration.ZERO) = guarded { it.onAppForeground(runAfter) }

    fun onAppBackground() = guarded { it.onAppBackground() }

    fun onPostAuthenticated() = guarded { it.onPostAuthenticated() }

    suspend fun onBeforeLogout(hasSession: Boolean = true) = guarded { it.onBeforeLogout(hasSession) }

    suspend fun forgetDrive() = guarded { it.forgetDrive() }

    suspend fun onWake(remaining: Duration, isBackupPush: Boolean = true) = guarded { it.onWake(remaining, isBackupPush) }

    private inline fun guarded(call: (PhotoBackupController) -> Unit) {
        try {
            call(controller)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(tag = "PhotoBackupEntry", throwable = e) { "backup call failed" }
        }
    }
}

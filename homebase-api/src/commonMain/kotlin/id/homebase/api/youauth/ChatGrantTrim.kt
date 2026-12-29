package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.coroutines.supervisedScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/** This app gives up its grants on the mini apps' drives it no longer asks for, as its own grants show them, read or from the socket's handshake answer; they use their own sign-in. */
class ChatGrantTrim internal constructor(
    private val drops: (Uuid) -> Boolean,
    private val drop: suspend (List<Uuid>) -> Unit,
    private val scope: CoroutineScope,
) {
    constructor(appDrives: AppDrives, grants: SecurityContextProvider, keep: Set<Uuid>) :
        this({ appDrives.appOf(it) != null && it !in keep }, grants::dropGrants, supervisedScope("chat-grant-trim"))

    // The server grants Read on every anonymous drive without its storage key, which isn't the app's to drop.
    fun trim(granted: PermissionContext) {
        val held = granted.driveGrants
            .filter { it.hasStorageKey || it.isZeroKnowledge || it.permissionedDrive.permission != listOf(DrivePermission.Read) }
            .mapNotNull { Uuid.parseOrNull(it.permissionedDrive.drive.alias) }
            .filter(drops)
            .distinct()
        if (held.isEmpty()) return
        scope.launch {
            try {
                drop(held)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The next grant read tries again.
                Logger.w(tag = "ChatGrantTrim", throwable = e) { "dropping this app's grants on ${held.size} mini-app drives failed" }
            }
        }
    }
}

package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.coroutines.supervisedScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/** This app gives up its grants on the drives the mini apps own, as its own grant read finds them; they use their own sign-in. */
class ChatGrantTrim internal constructor(
    private val isMiniAppDrive: (Uuid) -> Boolean,
    // Mini-app drives this app's own token still reads and writes, until it no longer does.
    private val keep: Set<Uuid>,
    private val drop: suspend (List<Uuid>) -> Unit,
    private val scope: CoroutineScope,
) {
    constructor(appDrives: AppDrives, grants: SecurityContextProvider, keep: Set<Uuid>) :
        this({ appDrives.appOf(it) != null }, keep, grants::dropGrants, supervisedScope("chat-grant-trim"))

    // The server grants Read on every anonymous drive without its storage key, which isn't the app's to drop.
    fun trim(context: SecurityContext) {
        val held = context.driveGrants
            .filter { it.hasStorageKey || it.isZeroKnowledge || it.permissionedDrive.permission != listOf(DrivePermission.Read) }
            .mapNotNull { Uuid.parseOrNull(it.permissionedDrive.drive.alias) }
            .filter { isMiniAppDrive(it) && it !in keep }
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

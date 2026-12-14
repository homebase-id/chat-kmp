package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.management.AppDriveGrantsProvider
import id.homebase.api.coroutines.supervisedScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/**
 * This app gives up its grants on the drives the mini apps own, each of which they use on their own sign-in. A sign-in
 * can grant one back (a private drive it creates), so it's asked after each sign-in again too.
 */
class ChatGrantTrim internal constructor(
    private val appDrives: AppDrives,
    private val drop: suspend (List<Uuid>) -> Unit,
    signedInAgain: Flow<Unit>,
    private val scope: CoroutineScope,
) {
    constructor(appDrives: AppDrives, grants: AppDriveGrantsProvider, signedInAgain: Flow<Unit>) :
        this(appDrives, grants::dropGrants, signedInAgain, supervisedScope("chat-grant-trim"))

    init {
        scope.launch { signedInAgain.collect { drop() } }
    }

    fun dropNow() {
        scope.launch { drop() }
    }

    // A failure is tried again at the next start or sign-in again.
    private suspend fun drop() {
        val drives = appDrives.apps.values.flatten().map { it.alias }
        if (drives.isEmpty()) return
        try {
            drop(drives)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "ChatGrantTrim", throwable = e) { "dropping this app's grants on ${drives.size} mini-app drives failed" }
        }
    }
}

package id.homebase.core.auth

import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.core.sync.DriveRegistry
import kotlinx.coroutines.withContext

/** Keys first: a private Chat drive's list opens only with its key. */
suspend fun fillDeviceAtSignIn(driveRegistry: DriveRegistry) {
    withContext(ioDispatcher) {
        ZkKeyStore.reread()
        driveRegistry.bootstrap(deferServerReconcile = true)
    }
}

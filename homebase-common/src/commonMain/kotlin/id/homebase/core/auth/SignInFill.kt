package id.homebase.core.auth

import id.homebase.api.youauth.ZkKeyStore
import id.homebase.core.sync.DriveRegistry

/** A sign-in's last step, so the start after it finds both on the device. Keys first: a private Chat drive's list opens only with its key. */
suspend fun fillDeviceAtSignIn(driveRegistry: DriveRegistry) {
    ZkKeyStore.reread()
    driveRegistry.bootstrap()
}

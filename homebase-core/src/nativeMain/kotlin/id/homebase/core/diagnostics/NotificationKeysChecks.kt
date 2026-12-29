package id.homebase.core.diagnostics

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.crypto.ZkLock
import id.homebase.api.diagnostics.CheckReport
import id.homebase.api.diagnostics.checkRun
import id.homebase.api.diagnostics.launchChecks
import id.homebase.api.share.NotificationExtensionStore
import id.homebase.api.youauth.CallerContext
import id.homebase.api.youauth.CredentialStorage
import id.homebase.api.youauth.DriveGrant
import id.homebase.api.youauth.DriveReference
import id.homebase.api.youauth.PermissionContext
import id.homebase.api.youauth.PermissionGroup
import id.homebase.api.youauth.PermissionedDrive
import id.homebase.api.youauth.SecurityContext
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.core.AppStartup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatformTools
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.seconds

/**
 * What the app leaves in the app group's real keychain for the notification extension, from a private Chat drive's
 * keys to a sign-out. It signs out, so it refuses to run in an app that is signed in.
 */
object NotificationKeysChecks {
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val me = OdinId("frodo.homebase.invalid")

    /** [run] for Swift, called back on a background thread. */
    fun runChecks(onDone: (CheckReport) -> Unit) {
        launchChecks({ run() }, onDone)
    }

    suspend fun run(): CheckReport = checkRun {
        withContext(Dispatchers.Main) { suspendCancellableCoroutine { started -> AppStartup.whenStarted { started.resume(Unit) } } }
        if (CredentialStorage.hasStoredCredentials()) {
            fail("this app is signed in: run the checks on a simulator that isn't")
            return@checkRun
        }
        val koin = KoinPlatformTools.defaultContext().get()
        val signIn = koin.get<YouAuthFlowManager>()
        val credentials = ApiCredentials.create(me, "token", SecureByteArray(ByteArrayUtil.getRndByteArray(16)))
        val firstKey = ByteArrayUtil.getRndByteArray(16)
        val writeOnlyKey = ByteArrayUtil.getRndByteArray(185)
        try {
            ZkKeyStore.saveAppKey(appKey)
            NotificationExtensionStore.publishCredentials(credentials)

            verify("at a start, the keys the app already holds are shared for its identity only") {
                ZkKeyStore.openDriveKeys(chatGrant(firstKey, writeOnlyKey))
                koin.get<CredentialsManager>().setActiveCredentials(credentials)
                require(becomes { holds(firstKey, writeOnlyKey) }) { "the keys weren't shared" }
                require(NotificationExtensionStore.readChatDriveKeys(OdinId("sam.homebase.invalid")) == null) { "another identity got them" }
            }
            verify("a changed key replaces the shared one") {
                val newKey = ByteArrayUtil.getRndByteArray(16)
                ZkKeyStore.openDriveKeys(chatGrant(newKey, writeOnlyKey))
                require(becomes { holds(newKey, writeOnlyKey) }) { "the old key is still shared" }
            }
            verify("a Chat drive that isn't private shares no keys, and the credentials stay") {
                ZkKeyStore.openDriveKeys(SecurityContext(CallerContext(securityLevel = "app"), PermissionContext(emptyList())))
                require(becomes { NotificationExtensionStore.readChatDriveKeys(me) == null }) { "the keys are still shared" }
                require(NotificationExtensionStore.readCredentials()?.domain == me) { "the credentials are gone" }
            }
            verify("sign-out leaves the extension no keys and no credentials") {
                ZkKeyStore.openDriveKeys(chatGrant(firstKey, writeOnlyKey))
                require(becomes { holds(firstKey, writeOnlyKey) }) { "the keys weren't shared again" }
                signIn.logout(force = true)
                require(NotificationExtensionStore.readChatDriveKeys(me) == null) { "the keys are still shared" }
                require(NotificationExtensionStore.readCredentials() == null) { "the credentials are still shared" }
            }
        } finally {
            signIn.logout(force = true)
        }
    }

    private fun holds(driveKey: ByteArray, writeOnlyKey: ByteArray): Boolean {
        val shared = NotificationExtensionStore.readChatDriveKeys(me) ?: return false
        return shared.driveKey.contentEquals(driveKey) && shared.writeOnlyKey.contentEquals(writeOnlyKey)
    }

    private suspend fun becomes(condition: () -> Boolean): Boolean =
        withTimeoutOrNull(5.seconds) { while (!condition()) delay(20); true } ?: false

    private suspend fun chatGrant(driveKey: ByteArray, writeOnlyKey: ByteArray): SecurityContext {
        val drive = SystemDriveConstants.chatDrive
        val grant = DriveGrant(
            permissionedDrive = PermissionedDrive(DriveReference(drive.alias.toString(), drive.type.toString()), emptyList()),
            zkAppKeyEncryptedStorageKey = Base64.encode(ZkLock.lock(driveKey, appKey)),
            zkStorageKeyEncryptedWriteOnlyPrivateKey = Base64.encode(ZkLock.lock(writeOnlyKey, driveKey)),
        )
        return SecurityContext(CallerContext(securityLevel = "app"), PermissionContext(listOf(PermissionGroup(driveGrants = listOf(grant)))))
    }
}

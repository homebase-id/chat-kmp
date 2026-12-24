@file:OptIn(ExperimentalUuidApi::class, ExperimentalCoroutinesApi::class)

package id.homebase.core.privatedrive

import id.homebase.api.client.NetworkException
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.crypto.ZkLock
import id.homebase.api.youauth.AppDriveKeys
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.api.youauth.CallerContext
import id.homebase.api.youauth.DriveGrant
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DriveReference
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.PermissionContext
import id.homebase.api.youauth.PermissionGroup
import id.homebase.api.youauth.PermissionedDrive
import id.homebase.api.youauth.SecurityContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

// The banners' state as read from the app's own grant, with the app's real drive keys.
class AppDriveStateTest {
    private val drive = PrivateDrive(Uuid.random(), emptyList())
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val session = AppSession(HomebaseApp("vault", Uuid.random()))
    private var server: SecurityContext? = null
    private var failure: Exception? = null
    private val keys = AppDriveKeys(session, { failure?.let { throw it }; server ?: throw NetworkException(IOException("unreachable")) })
    private val rereads = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private suspend fun signIn(token: String) =
        session.show(AppSignIns(OdinId("frodo.dotyou.cloud"), mapOf("vault" to AppSignIn(token, Base64.encode(ByteArray(16) { 7 }), Base64.encode(appKey)))))

    private suspend fun grant(zeroKnowledge: Boolean, withKey: Boolean) = SecurityContext(
        CallerContext(securityLevel = "app"),
        PermissionContext(listOf(PermissionGroup(driveGrants = listOf(DriveGrant(
            permissionedDrive = PermissionedDrive(DriveReference(drive.alias.toString(), Uuid.random().toString()), listOf(DrivePermission.Read)),
            isZeroKnowledge = zeroKnowledge,
            zkAppKeyEncryptedStorageKey = if (withKey) Base64.encode(ZkLock.lock(ByteArrayUtil.getRndByteArray(16), appKey)) else null,
        ))))),
    )

    private fun TestScope.states(): List<ReadDriveState> = mutableListOf<ReadDriveState>().also { seen ->
        backgroundScope.launch { appDriveState(drive, session, keys, rereads).toList(seen) }
        runCurrent()
    }

    @Test
    fun aPrivateDriveThisSignInHasNoKeyForAsksForASignInOnceTheGrantIsRead() = runTest {
        signIn("token-1")
        server = grant(zeroKnowledge = true, withKey = false)

        assertEquals(listOf(ReadDriveState("token-1", null), ReadDriveState("token-1", PrivateDriveState(needsSignIn = true))), states())
    }

    @Test
    fun aDriveNotPrivateYetIsOfferedToBeMadePrivate() = runTest {
        signIn("token-1")
        server = grant(zeroKnowledge = false, withKey = false)

        assertEquals(ReadDriveState("token-1", PrivateDriveState(offerMakePrivate = true)), states().last())
    }

    @Test
    fun anUnreachableGrantStaysUnknownUntilAReadAgainFindsIt() = runTest {
        signIn("token-1")
        val seen = states()
        assertEquals(listOf(ReadDriveState("token-1", null)), seen.distinct())

        server = grant(zeroKnowledge = true, withKey = true)
        keys.forget()
        rereads.emit(Unit)
        runCurrent()

        assertEquals(ReadDriveState("token-1", PrivateDriveState()), seen.last())
    }

    @Test
    fun aGrantTheServerWontGiveIsAGuessNotRemembered() = runTest {
        signIn("token-1")
        failure = IllegalStateException("refused")

        assertEquals(ReadDriveState("token-1", PrivateDriveState(), known = false), states().last())
    }

    @Test
    fun aStartThatHasNotReadTheAppsSignInKnowsNothingAndASetUpShowsNoBanner() = runTest {
        val seen = states()
        assertEquals(listOf(ReadDriveState(null, null)), seen.distinct())

        session.show(null)
        runCurrent()

        assertEquals(ReadDriveState(null, PrivateDriveState()), seen.last())
    }
}

package id.homebase.api.client

import id.homebase.api.client.drives.FileDecryptionException
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class FailureKindTest {

    @Test
    fun eachFailureIsReadByWhoCanFixIt() {
        assertEquals(FailureKind.Network, FailureKind.of(NetworkException(IOException("no route to host"))))
        assertEquals(FailureKind.Server, FailureKind.of(ServerException(503, null, null)))
        assertEquals(FailureKind.Server, FailureKind.of(ServerException(429, null, null)), "too many requests clears up by itself")
        assertEquals(FailureKind.Other, FailureKind.of(ServerException(418, null, null)), "another 4xx doesn't")
        assertEquals(FailureKind.SessionExpired, FailureKind.of(UnauthorizedException()))
        assertEquals(FailureKind.PermissionDenied, FailureKind.of(ForbiddenException()))
        assertEquals(FailureKind.NoDriveKey, FailureKind.of(FileDecryptionException.NoDriveKey(Uuid.random())))
        assertEquals(FailureKind.Other, FailureKind.of(IllegalStateException("a bug")))
        assertEquals(FailureKind.Server, FailureKind.of(ClientException(400, OdinClientErrorCode.RemoteServerReturnedUnavailable, "peer owner down", null, ProblemDetails())), "over peer, the owner's server down")
        assertEquals(FailureKind.Other, FailureKind.of(ClientException(400, OdinClientErrorCode.UnhandledScenario, "bad request", null, ProblemDetails())))
    }

    @Test
    fun aCauseIsReadThroughTheExceptionsThatWrapIt() {
        assertEquals(FailureKind.SessionExpired, FailureKind.of(IllegalStateException("wrapped", UnauthorizedException())))
        assertEquals(FailureKind.NoDriveKey, FailureKind.of(RuntimeException(FileDecryptionException.NoDriveKey(Uuid.random()))))
        assertEquals(FailureKind.Server, FailureKind.of(IllegalStateException("wrapped", ServerException(503, null, null))))
    }

    @Test
    fun aCauseChainThatLoopsIsReadToItsEnd() {
        val a = Looped()
        a.next = RuntimeException("b", a)

        assertEquals(FailureKind.Other, FailureKind.of(a))
    }

    @Test
    fun onlyNetworkAndServerFailuresClearUpByThemselves() {
        assertTrue(FailureKind.Network.clearsUpByItself && FailureKind.Server.clearsUpByItself)
        assertFalse(FailureKind.entries.filter { it != FailureKind.Network && it != FailureKind.Server }.any { it.clearsUpByItself })
    }
}

private class Looped : Exception("a") {
    var next: Throwable? = null
    override val cause: Throwable? get() = next
}

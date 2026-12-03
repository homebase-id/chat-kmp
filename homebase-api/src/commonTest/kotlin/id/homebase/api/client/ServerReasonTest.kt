package id.homebase.api.client

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerReasonTest {
    private fun problem(title: String?) = ProblemDetails(title = title)
    private fun refused(title: String?) = ClientException(400, message = "refused", correlationId = null, problem = problem(title))

    @Test
    fun aClientErrorsTitleIsTheReason() {
        assertEquals("Folder is full", refused("Folder is full").serverReason())
    }

    @Test
    fun aWrappedFailureStillGivesItsReason() {
        assertEquals("Folder is full", IllegalStateException("upload step", refused("Folder is full")).serverReason())
    }

    @Test
    fun aRefusalsAndAServerFaultsWordsAreNotQuoted() {
        assertNull(ForbiddenException(problem("bob.id isn't granted the drive Read")).serverReason())
        assertNull(ServerException(500, null, problem("Internal Server Error")).serverReason())
    }

    @Test
    fun aPeersDownServerAndTheAppsOwnCheckAreNotQuoted() {
        val down = ClientException(400, OdinClientErrorCode.RemoteServerReturnedInternalServerError, "down", null, problem("Remote server returned 500"))
        assertNull(down.serverReason())
        assertNull(refused("Upload validation failed: thumbnail too big").serverReason())
    }

    @Test
    fun noWordsNoReason() {
        assertNull(refused("  ").serverReason())
        assertNull(RuntimeException("connection reset").serverReason())
    }

    @Test
    fun theServersAnswerCarriesItsStatusCodeAndCorrelationId() {
        val forbidden = ForbiddenException(ProblemDetails(rawErrorCode = JsonPrimitive("driveNotGranted"), rawCorrelationId = "c-42"))
        assertEquals(ServerAnswer(403, "driveNotGranted", "c-42"), IllegalStateException("share step", forbidden).serverAnswer())
        assertEquals(ServerAnswer(500, null, "c-7"), ServerException(500, "c-7", null).serverAnswer())
    }

    @Test
    fun onlyATransportFailureIsALostConnection() {
        assertTrue(IllegalStateException("step", NetworkException(RuntimeException("timeout"))).lostConnection())
        assertFalse(kotlinx.io.IOException("No space left on device").lostConnection())
        assertFalse(ForbiddenException(null).lostConnection())
    }

    @Test
    fun noAnswerWithoutAServer() {
        assertNull(RuntimeException("connection reset").serverAnswer())
        assertNull(refused("Upload validation failed: thumbnail too big").serverAnswer())
    }
}

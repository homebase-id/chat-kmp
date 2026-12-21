package id.homebase.core.util

import id.homebase.api.client.ClientException
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.NetworkException
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.ServerException
import id.homebase.resources.MR
import id.homebase.resources.error_server_busy
import id.homebase.resources.error_unknown
import id.homebase.resources.error_unreachable
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class FailureReasonTest {
    @Test
    fun aLostConnectionSaysSoNotTheEnginesText() {
        val tls = NetworkException(IOException("A TLS error caused the secure connection to fail"))
        assertEquals(FailureReason.Known(MR.string.error_unreachable), tls.failureReason())
        assertEquals(FailureReason.Known(MR.string.error_unreachable), IllegalStateException("send", tls).failureReason())
    }

    @Test
    fun aServerRefusalGivesOnlyTheServersReason() {
        val refused = ClientException(400, message = "Folder is full (status=400, correlationId=abc)", correlationId = "abc", problem = ProblemDetails(title = "Folder is full"))
        assertEquals(FailureReason.Quoted("Folder is full"), refused.failureReason())
    }

    @Test
    fun aServerAnswerWithoutAReasonNeverQuotesItsStatusOrIds() {
        assertEquals(FailureReason.Known(MR.string.error_server_busy), ServerException(500, "abc", ProblemDetails(title = "Internal Server Error")).failureReason())
        assertEquals(FailureReason.Known(MR.string.error_unknown), ForbiddenException(ProblemDetails(title = "bob.id isn't granted the drive Read")).failureReason())
    }

    @Test
    fun aFailureOnTheDeviceKeepsItsOwnReason() {
        assertEquals(FailureReason.Quoted("No space left on device"), IOException("No space left on device").failureReason())
        assertEquals(FailureReason.Known(MR.string.error_unknown), IllegalStateException().failureReason())
    }
}

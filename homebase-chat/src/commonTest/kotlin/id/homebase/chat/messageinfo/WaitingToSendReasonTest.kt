package id.homebase.chat.messageinfo

import id.homebase.api.client.ClientException
import id.homebase.api.client.NetworkException
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.ServerException
import id.homebase.api.client.StorageFullException
import id.homebase.api.client.UnauthorizedException
import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.error_sign_in_again
import id.homebase.resources.msg_storage_full
import id.homebase.resources.msg_waiting_last_attempt_failed
import id.homebase.resources.msg_waiting_server_busy
import id.homebase.resources.msg_waiting_unreachable
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class WaitingToSendReasonTest {
    @Test
    fun aLostConnectionSaysSoWithoutAskingToTryAgain() {
        val lost = NetworkException(IOException("Error Domain=NSURLErrorDomain Code=-1005 UserInfo={NSErrorFailingURLStringKey=https://frodo.demo.rocks/api}"))
        assertEquals(FailureReason.Known(MR.string.msg_waiting_unreachable), lost.waitingToSendReason())
    }

    @Test
    fun aServerRefusalGivesTheServersReason() {
        val refused = ClientException(400, message = "Folder is full (status=400, correlationId=abc)", correlationId = "abc", problem = ProblemDetails(title = "Folder is full"))
        assertEquals(FailureReason.Quoted("Folder is full"), refused.waitingToSendReason())
    }

    @Test
    fun aFullStorageKeepsItsOwnMessage() {
        assertEquals(FailureReason.Known(MR.string.msg_storage_full), StorageFullException(null, ProblemDetails(title = "Storage full")).waitingToSendReason())
    }

    @Test
    fun aServerDownOrASignInNeededSaysSo() {
        assertEquals(FailureReason.Known(MR.string.msg_waiting_server_busy), ServerException(503, "abc", null).waitingToSendReason())
        assertEquals(FailureReason.Known(MR.string.error_sign_in_again), UnauthorizedException().waitingToSendReason())
    }

    @Test
    fun anUnknownFailureNeverShowsItsOwnText() {
        val unknown = FailureReason.Known(MR.string.msg_waiting_last_attempt_failed)
        assertEquals(unknown, IllegalStateException("/data/user/0/id.homebase/files/outbox-temp/1.bin").waitingToSendReason())
        assertEquals(unknown, IOException("open failed: ENOENT").waitingToSendReason())
        assertEquals(unknown, IllegalStateException().waitingToSendReason())
        assertEquals(unknown, ClientException(400, message = "status=400", correlationId = "abc", problem = ProblemDetails()).waitingToSendReason())
    }
}

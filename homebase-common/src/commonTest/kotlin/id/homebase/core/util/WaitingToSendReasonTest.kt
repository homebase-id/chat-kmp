package id.homebase.core.util

import id.homebase.api.client.ClientException
import id.homebase.api.client.NetworkException
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.ServerException
import id.homebase.api.client.StorageFullException
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.sync.database.UploadFailure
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
    private fun Throwable.reason() = UploadFailure.of(this).waitingToSendReason()

    @Test
    fun aLostConnectionSaysSoWithoutAskingToTryAgain() {
        val lost = NetworkException(IOException("Error Domain=NSURLErrorDomain Code=-1005 UserInfo={NSErrorFailingURLStringKey=https://frodo.demo.rocks/api}"))
        assertEquals(FailureReason.Known(MR.string.msg_waiting_unreachable), lost.reason())
    }

    @Test
    fun aServerRefusalGivesTheServersReason() {
        val refused = ClientException(400, message = "Folder is full (status=400, correlationId=abc)", correlationId = "abc", problem = ProblemDetails(title = "Folder is full"))
        assertEquals(FailureReason.Quoted("Folder is full"), refused.reason())
    }

    @Test
    fun aFullStorageKeepsItsOwnMessage() {
        assertEquals(FailureReason.Known(MR.string.msg_storage_full), StorageFullException(null, ProblemDetails(title = "Storage full")).reason())
    }

    @Test
    fun aServerDownOrASignInNeededSaysSo() {
        assertEquals(FailureReason.Known(MR.string.msg_waiting_server_busy), ServerException(503, "abc", null).reason())
        assertEquals(FailureReason.Known(MR.string.error_sign_in_again), UnauthorizedException().reason())
    }

    @Test
    fun anUnknownFailureNeverShowsItsOwnText() {
        val unknown = FailureReason.Known(MR.string.msg_waiting_last_attempt_failed)
        assertEquals(unknown, IllegalStateException("/data/user/0/id.homebase/files/outbox-temp/1.bin").reason())
        assertEquals(unknown, IOException("open failed: ENOENT").reason())
        assertEquals(unknown, IllegalStateException().reason())
        assertEquals(unknown, ClientException(400, message = "status=400", correlationId = "abc", problem = ProblemDetails()).reason())
    }
}

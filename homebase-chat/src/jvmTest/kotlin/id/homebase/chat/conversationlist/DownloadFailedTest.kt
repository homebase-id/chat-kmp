package id.homebase.chat.conversationlist

import id.homebase.api.client.ClientException
import id.homebase.api.client.NetworkException
import id.homebase.api.client.ProblemDetails
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.resources.MR
import id.homebase.resources.chat_error_downloading_file_detail
import id.homebase.resources.chat_error_downloading_unreachable
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadFailedTest {
    @Test
    fun aLostConnectionSaysSoInsteadOfTheEnginesError() {
        val cut = NetworkException(IOException("Error Domain=NSURLErrorDomain Code=-1200 \"A TLS error caused the secure connection to fail.\""))
        assertEquals(ShowErrorMessage(MR.string.chat_error_downloading_unreachable), downloadFailed(RuntimeException("download", cut)))
    }

    @Test
    fun aFailureOnTheDeviceOrAServerRefusalKeepsItsOwnReason() {
        val disk = IOException("No space left on device")
        assertEquals(ShowErrorMessage(MR.string.chat_error_downloading_file_detail, "No space left on device"), downloadFailed(disk))
        val refused = ClientException(400, message = "File not found", correlationId = null, problem = ProblemDetails(status = 400, title = "File not found"))
        assertEquals(ShowErrorMessage(MR.string.chat_error_downloading_file_detail, refused.message), downloadFailed(refused))
    }
}

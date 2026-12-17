package id.homebase.chat.conversationlist

import id.homebase.api.client.NetworkException
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.resources.MR
import id.homebase.resources.chat_error_downloading_file_detail
import id.homebase.resources.chat_error_downloading_unreachable
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadFailedTest {
    @Test
    fun aLostConnectionSaysSoAndAFailureOnTheDeviceKeepsItsOwnReason() {
        assertEquals(ShowErrorMessage(MR.string.chat_error_downloading_unreachable), downloadFailed(NetworkException(IOException("tls"))))
        assertEquals(
            ShowErrorMessage(MR.string.chat_error_downloading_file_detail, "No space left on device"),
            downloadFailed(IOException("No space left on device")),
        )
    }
}

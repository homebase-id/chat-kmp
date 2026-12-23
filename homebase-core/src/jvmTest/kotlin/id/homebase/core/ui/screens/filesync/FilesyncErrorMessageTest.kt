package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.ServerAnswer
import kotlinx.coroutines.flow.flowOf
import id.homebase.api.client.NetworkException
import java.io.FileNotFoundException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class FilesyncErrorMessageTest {

    @Test
    fun aLostConnectionIsToldAsOneWithNoAnswer() {
        val event = FilesyncError.MoveFailed.dueTo(IllegalStateException("move", NetworkException(UnknownHostException("frodo.me"))))
        assertTrue(event.unreachable)
        assertNull(event.answer)
    }

    @Test
    fun aFileGoneOnTheDeviceIsNotALostConnection() {
        assertFalse(FilesyncError.UploadFailed.dueTo(FileNotFoundException("picked.pdf")).unreachable)
    }

    @Test
    fun aServersRefusalIsNotALostConnection() {
        val event = FilesyncError.MoveFailed.dueTo(ForbiddenException(ProblemDetails(rawCorrelationId = "c-42")))
        assertFalse(event.unreachable)
        assertEquals("c-42", event.answer?.correlationId)
    }

    @Test
    fun detailsShowsWhatTheServerAnswered() = runDesktopComposeUiTest {
        val event = FilesyncUiEvent.Error(FilesyncError.MoveFailed, answer = ServerAnswer(403, "driveNotGranted", "c-42"))
        setContent {
            val snackbar = remember { SnackbarHostState() }
            FilesyncEventsEffect(flowOf(event), snackbar, onPreviewGone = {})
            SnackbarHost(snackbar)
        }
        onNodeWithText("Couldn't move it.").assertIsDisplayed()
        onNodeWithText("Details").performClick()
        onNodeWithText("Status: 403", substring = true).assertIsDisplayed()
        onNodeWithText("Correlation ID: c-42", substring = true).assertIsDisplayed()
    }

    @Test
    fun anErrorLeavesAnUndoAlone() = runDesktopComposeUiTest {
        setContent {
            val snackbar = remember { SnackbarHostState() }
            FilesyncEventsEffect(flowOf(FilesyncUiEvent.Removed(emptySet()), FilesyncUiEvent.Error(FilesyncError.UploadFailed)), snackbar, onPreviewGone = {})
            SnackbarHost(snackbar)
        }
        onNodeWithText("Undo").assertIsDisplayed()
    }

    @Test
    fun noConnectionSaysSo() = runDesktopComposeUiTest {
        setContent {
            val snackbar = remember { SnackbarHostState() }
            FilesyncEventsEffect(flowOf(FilesyncUiEvent.Error(FilesyncError.MoveFailed, unreachable = true)), snackbar, onPreviewGone = {})
            SnackbarHost(snackbar)
        }
        onNodeWithText("Couldn't move it. Couldn't reach your Homebase. Check your connection and try again.").assertIsDisplayed()
    }

    @Test
    fun aMessageGoesToTheSheetOverTheScreenAndOnlyThere() = runDesktopComposeUiTest {
        val screen = SnackbarHostState()
        val sheet = SnackbarHostState()
        setContent {
            FilesyncEventsEffect(flowOf(FilesyncUiEvent.Error(FilesyncError.UploadFailed)), screen, over = { sheet }, onPreviewGone = {})
        }
        waitUntil(timeoutMillis = 5_000) { sheet.currentSnackbarData != null }
        assertNull(screen.currentSnackbarData)
    }
}

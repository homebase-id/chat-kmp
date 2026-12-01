package id.homebase.core.ui.screens.moments

import id.homebase.api.video.VideoProcessingPhase
import kotlin.test.Test
import kotlin.test.assertEquals

class ProcessingStatusTest {

    // Between processing and the upload's first byte the overlay said "Done" with a spinner.
    @Test
    fun aProcessedVideoIsSendingNotDone() {
        assertEquals(UploadStatus.Sending, processingStatus(VideoProcessingPhase.COMPLETE, 0f))
    }

    @Test
    fun everyOtherStepShowsItsProgress() {
        VideoProcessingPhase.entries.filter { it != VideoProcessingPhase.COMPLETE }.forEach { phase ->
            assertEquals(UploadStatus.Processing(0.4f, phase), processingStatus(phase, 0.4f))
        }
    }
}

package id.homebase.core.ui.screens.moments

import id.homebase.api.video.VideoProcessingPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProcessingStatusTest {
    private val compressing = UploadStatus.Processing(0.5f, VideoProcessingPhase.COMPRESSING)

    @Test
    fun aProcessedVideoWaitsForItsSendToBeQueued() {
        assertNull(processingStatus(compressing, VideoProcessingPhase.COMPLETE, 0f))
    }

    @Test
    fun aStepShowsItsProgress() {
        assertEquals(UploadStatus.Processing(0.6f, VideoProcessingPhase.COMPRESSING), processingStatus(compressing, VideoProcessingPhase.COMPRESSING, 0.6f))
        assertEquals(UploadStatus.Processing(0f, VideoProcessingPhase.THUMBNAIL), processingStatus(null, VideoProcessingPhase.THUMBNAIL, 0f))
    }

    @Test
    fun aStepAfterTheSendWasQueuedIsIgnored() {
        listOf(UploadStatus.Sending, UploadStatus.Uploading(0.3f), UploadStatus.Completed, UploadStatus.Failed(permanent = false)).forEach { later ->
            assertNull(processingStatus(later, VideoProcessingPhase.SEGMENTING, 1f), "$later")
        }
    }

    // The next video of the same send starts its steps over.
    @Test
    fun aNewStepIsShownEvenIfItComesEarlierInTheList() {
        val segmenting = UploadStatus.Processing(1f, VideoProcessingPhase.SEGMENTING)
        assertEquals(UploadStatus.Processing(0f, VideoProcessingPhase.THUMBNAIL), processingStatus(segmenting, VideoProcessingPhase.THUMBNAIL, 0f))
    }

    @Test
    fun preparingOnlyStartsAnEmptyEntry() {
        assertEquals(UploadStatus.Preparing, preparingStatus(null))
        assertEquals(compressing, preparingStatus(compressing))
    }
}

package id.homebase.core.pdf

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PdfContractTest {

    @Test
    fun emptyBytesGiveNoThumbnail() = runTest {
        assertNull(generatePdfThumbnail(ByteArray(0), 200))
    }

    @Test
    fun nonPdfBytesGiveNoThumbnail() = runTest {
        assertNull(generatePdfThumbnail("definitely not a pdf".encodeToByteArray(), 200))
    }

    @Test
    fun missingFileGivesNoThumbnail() = runTest {
        assertNull(generatePdfThumbnailFromFile("/no/such/dir/missing.pdf", 200))
    }

    @Test
    fun nonPositiveWidthGivesNoThumbnail() = runTest {
        assertNull(generatePdfThumbnail("%PDF-1.4".encodeToByteArray(), 0))
        assertNull(generatePdfThumbnailFromFile("/no/such/dir/missing.pdf", -1))
    }

    @Test
    fun aPageTooTallForMemoryIsDrawnNarrower() {
        assertEquals(2.0, thumbnailScale(320.0, 480.0, 640))
        assertEquals(1.6, thumbnailScale(595.0, 10_000.0, 1600))
        assertFailsWith<IllegalArgumentException> { thumbnailScale(0.0, 842.0, 640) }
    }

    @Test
    fun rendererIsEmptyUntilOpened() {
        val renderer = PdfRenderer()
        assertEquals(0, renderer.pageCount)
        assertFailsWith<IllegalArgumentException> { renderer.renderPage(0, 100, 100) }
        renderer.close()
        renderer.close()
    }

    @Test
    fun openingAMissingFileThrowsAndLeavesNothingOpen() {
        val renderer = PdfRenderer()
        assertFailsWith<Throwable> { renderer.open("/no/such/dir/missing.pdf") }
        assertEquals(0, renderer.pageCount)
        renderer.close()
    }
}

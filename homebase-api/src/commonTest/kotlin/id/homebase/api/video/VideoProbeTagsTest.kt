package id.homebase.api.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VideoProbeTagsTest {

    // --- bitDepthFromPixFmt (#959: null when undeterminable, never a fail-open 8) ---

    @Test fun bitDepth_null_pixFmt_isNull() = assertNull(bitDepthFromPixFmt(null))
    @Test fun bitDepth_blank_pixFmt_isNull() = assertNull(bitDepthFromPixFmt("  "))

    @Test fun bitDepth_yuv420p_is8() = assertEquals(8, bitDepthFromPixFmt("yuv420p"))
    @Test fun bitDepth_yuv420p10le_is10() = assertEquals(10, bitDepthFromPixFmt("yuv420p10le"))
    @Test fun bitDepth_p010le_is10() = assertEquals(10, bitDepthFromPixFmt("p010le"))
    @Test fun bitDepth_12bit_is12() = assertEquals(12, bitDepthFromPixFmt("yuv420p12le"))
    @Test fun bitDepth_caseAndSpace_normalized() = assertEquals(10, bitDepthFromPixFmt("  YUV420P10LE "))
}

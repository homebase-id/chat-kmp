package id.homebase.api.video

import id.homebase.api.image.ImageHeaderParser
import id.homebase.api.image.ImageSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking

class AvFoundationVideoDecoderTest {

    @Test
    fun anAnamorphicVideosFullPosterIsAsWideAsItIsShown() = runBlocking<Unit> {
        withAnamorphicVideo { path ->
            val poster = assertNotNull(VideoThumbnailService.extractPosterFrame(path, fullSize = true), "no poster")
            assertEquals(ImageSize(960, 540), ImageHeaderParser.parse(poster))
        }
    }
}

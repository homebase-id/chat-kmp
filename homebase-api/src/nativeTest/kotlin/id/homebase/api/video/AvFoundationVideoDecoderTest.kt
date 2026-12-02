@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package id.homebase.api.video

import id.homebase.api.image.ImageHeaderParser
import id.homebase.api.image.ImageSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import id.homebase.api.foundation.toByteArray
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.coroutines.runBlocking
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterInputPixelBufferAdaptor
import platform.AVFoundation.AVFileTypeMPEG4
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeH264
import platform.AVFoundation.AVVideoCompressionPropertiesKey
import platform.AVFoundation.AVVideoHeightKey
import platform.AVFoundation.AVVideoPixelAspectRatioHorizontalSpacingKey
import platform.AVFoundation.AVVideoPixelAspectRatioKey
import platform.AVFoundation.AVVideoPixelAspectRatioVerticalSpacingKey
import platform.AVFoundation.AVVideoWidthKey
import platform.CoreMedia.CMTimeMake
import platform.CoreVideo.CVPixelBufferPoolCreatePixelBuffer
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferRelease
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.dataWithBytes
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSThread
import platform.Foundation.NSUUID

class AvFoundationVideoDecoderTest {

    @Test
    fun anAnamorphicVideosFullPosterIsAsWideAsItIsShown() = runBlocking<Unit> {
        val path = "${NSTemporaryDirectory()}anamorphic_${NSUUID.UUID().UUIDString}.mp4"
        try {
            writeAnamorphicVideo(path, storedWidth = 720, storedHeight = 540, parHorizontal = 4, parVertical = 3)
            val poster = assertNotNull(VideoThumbnailService.extractPosterFrame(path, fullSize = true), "no poster")
            assertEquals(ImageSize(960, 540), ImageHeaderParser.parse(poster))
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(path, null)
        }
    }
}

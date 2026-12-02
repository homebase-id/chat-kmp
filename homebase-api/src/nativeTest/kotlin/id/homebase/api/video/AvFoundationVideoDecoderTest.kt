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

    private fun writeAnamorphicVideo(path: String, storedWidth: Int, storedHeight: Int, parHorizontal: Int, parVertical: Int) = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        val writer = checkNotNull(AVAssetWriter(fileUrl(path), AVFileTypeMPEG4, error.ptr)) { "writer: ${error.value}" }
        val input = AVAssetWriterInput(
            AVMediaTypeVideo,
            mapOf<Any?, Any?>(
                AVVideoCodecKey to AVVideoCodecTypeH264,
                AVVideoWidthKey to storedWidth,
                AVVideoHeightKey to storedHeight,
                AVVideoCompressionPropertiesKey to mapOf<Any?, Any?>(
                    AVVideoPixelAspectRatioKey to mapOf<Any?, Any?>(
                        AVVideoPixelAspectRatioHorizontalSpacingKey to parHorizontal,
                        AVVideoPixelAspectRatioVerticalSpacingKey to parVertical,
                    ),
                ),
            ),
        )
        val adaptor = AVAssetWriterInputPixelBufferAdaptor(input, null)
        writer.addInput(input)
        check(writer.startWriting()) { "start: ${writer.error}" }
        writer.startSessionAtSourceTime(CMTimeMake(0, 30))
        for (frame in 0 until 15) {
            while (!input.readyForMoreMediaData) NSThread.sleepForTimeInterval(0.01)
            val buffer = alloc<CVPixelBufferRefVar>()
            CVPixelBufferPoolCreatePixelBuffer(null, adaptor.pixelBufferPool, buffer.ptr)
            check(adaptor.appendPixelBuffer(checkNotNull(buffer.value), CMTimeMake(frame.toLong(), 30))) { "append: ${writer.error}" }
            CVPixelBufferRelease(buffer.value)
        }
        input.markAsFinished()
        var done = false
        writer.finishWritingWithCompletionHandler { done = true }
        while (!done) NSThread.sleepForTimeInterval(0.01)
        check(writer.error == null) { "finish: ${writer.error}" }
        storeStoredSizeInTrackHeader(path, storedWidth, storedHeight)
    }

    // Files from ffmpeg and cameras carry the stored size in tkhd and the pixel aspect only in pasp; AVAssetWriter writes the shown size there.
    private fun storeStoredSizeInTrackHeader(path: String, storedWidth: Int, storedHeight: Int) {
        val bytes = checkNotNull(NSData.dataWithContentsOfFile(path)).toByteArray()
        val tkhd = (0..bytes.size - 4).first { bytes[it] == 't'.code.toByte() && bytes[it + 1] == 'k'.code.toByte() && bytes[it + 2] == 'h'.code.toByte() && bytes[it + 3] == 'd'.code.toByte() }
        fun put(offset: Int, value: Int) {
            val fixed = value shl 16
            for (i in 0..3) bytes[tkhd + offset + i] = (fixed ushr (24 - 8 * i)).toByte()
        }
        put(80, storedWidth)
        put(84, storedHeight)
        check(bytes.usePinned { NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()).writeToFile(path, true) })
    }
}

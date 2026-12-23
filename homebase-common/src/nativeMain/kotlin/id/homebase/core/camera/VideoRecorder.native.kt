@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.core.camera

import co.touchlab.kermit.Logger
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.useContents
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetWriter
import platform.AVFoundation.AVAssetWriterInput
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVAssetWriterStatusWriting
import platform.AVFoundation.AVCaptureAudioDataOutput
import platform.AVFoundation.AVCaptureAudioDataOutputSampleBufferDelegateProtocol
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureVideoDataOutput
import platform.AVFoundation.AVCaptureVideoDataOutputSampleBufferDelegateProtocol
import platform.AVFoundation.AVFileTypeQuickTimeMovie
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.mediaType
import platform.AVFoundation.timeRange
import platform.AVFoundation.tracks
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeH264
import platform.AVFoundation.AVVideoHeightKey
import platform.AVFoundation.AVVideoWidthKey
import platform.CoreMedia.CMFormatDescriptionGetMediaType
import platform.CoreMedia.CMSampleBufferGetFormatDescription
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeCompare
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.kCMMediaType_Audio
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create

/**
 * Writes one take at a time into a QuickTime movie: frames from the camera session's [videoOutput] and samples from the
 * separate audio session's [audioOutput]. Both deliver on [queue], where all its state lives, so buffers need no retain.
 */
internal class VideoRecorder :
    NSObject(),
    AVCaptureVideoDataOutputSampleBufferDelegateProtocol,
    AVCaptureAudioDataOutputSampleBufferDelegateProtocol {

    class Callbacks(val onStarted: () -> Unit, val onFinished: (url: NSURL, usable: Boolean, error: NSError?) -> Unit)

    private class Take(val url: NSURL, val audio: Boolean, val notBefore: CValue<CMTime>, val callbacks: Callbacks) {
        var writer: AVAssetWriter? = null
        var startTime: CValue<CMTime>? = null
        var firstAudioTime: CValue<CMTime>? = null
        var videoInput: AVAssetWriterInput? = null
        var audioInput: AVAssetWriterInput? = null
        var lastVideoTime: CValue<CMTime>? = null
    }

    private val queue = dispatch_queue_create("id.homebase.camera.recording", null)
    val videoOutput = AVCaptureVideoDataOutput()
    val audioOutput = AVCaptureAudioDataOutput()
    private var take: Take? = null

    init {
        videoOutput.alwaysDiscardsLateVideoFrames = false
    }

    // Attached only while a take records, so an idle camera doesn't hand every frame to Kotlin.
    private fun deliver(on: Boolean) {
        videoOutput.setSampleBufferDelegate(if (on) this else null, if (on) queue else null)
        audioOutput.setSampleBufferDelegate(if (on) this else null, if (on) queue else null)
    }

    /** Frames stamped before [notBefore], on the camera session's clock, still carry the previous rotation or mirroring and are skipped. */
    fun begin(url: NSURL, audio: Boolean, notBefore: CValue<CMTime>, callbacks: Callbacks) = dispatch_async(queue) {
        take?.let(::finish)
        take = Take(url, audio, notBefore, callbacks)
        deliver(true)
    }

    /** Finishes the take; one that never got a frame finishes unusable, with no error. */
    fun stop() = dispatch_async(queue) { take?.let(::finish) }

    override fun captureOutput(output: AVCaptureOutput, didOutputSampleBuffer: CMSampleBufferRef?, fromConnection: AVCaptureConnection) {
        val take = take ?: return
        val buffer = didOutputSampleBuffer ?: return
        // Not `output === audioOutput`: Kotlin/Native wraps each ObjC reference anew, so identity never matches.
        val format = CMSampleBufferGetFormatDescription(buffer) ?: return
        if (CMFormatDescriptionGetMediaType(format) == kCMMediaType_Audio) {
            appendAudio(take, buffer)
            return
        }
        val writer = take.writer ?: startWriting(take, buffer) ?: return
        val input = take.videoInput ?: return
        if (writer.status == AVAssetWriterStatusWriting && input.readyForMoreMediaData && input.appendSampleBuffer(buffer)) {
            take.lastVideoTime = CMSampleBufferGetPresentationTimeStamp(buffer)
        } else if (writer.status != AVAssetWriterStatusWriting) {
            finish(take)
        }
    }

    private fun appendAudio(take: Take, buffer: CMSampleBufferRef) {
        val writer = take.writer ?: return
        val input = take.audioInput ?: return
        if (writer.status != AVAssetWriterStatusWriting || !input.readyForMoreMediaData) return
        if (take.firstAudioTime == null) take.firstAudioTime = CMSampleBufferGetPresentationTimeStamp(buffer)
        if (!input.appendSampleBuffer(buffer) && writer.status != AVAssetWriterStatusWriting) finish(take)
    }

    private fun startWriting(take: Take, buffer: CMSampleBufferRef): AVAssetWriter? {
        val time = CMSampleBufferGetPresentationTimeStamp(buffer)
        if (CMTimeCompare(time, take.notBefore) < 0) return null
        val image = CMSampleBufferGetImageBuffer(buffer) ?: return null
        val width = CVPixelBufferGetWidth(image).toInt()
        val height = CVPixelBufferGetHeight(image).toInt()
        val writer = memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            AVAssetWriter.assetWriterWithURL(take.url, AVFileTypeQuickTimeMovie, err.ptr)
                ?: return null.also { fail(take, err.value) }
        }
        // H.264 like the old system picker, which Android receivers play, rather than HEVC.
        val videoSettings = videoOutput.recommendedVideoSettingsForVideoCodecType(AVVideoCodecTypeH264, AVFileTypeQuickTimeMovie).orEmpty() +
            mapOf<Any?, Any?>(AVVideoCodecKey to AVVideoCodecTypeH264, AVVideoWidthKey to width, AVVideoHeightKey to height)
        val video = AVAssetWriterInput.assetWriterInputWithMediaType(AVMediaTypeVideo, videoSettings)
        video.expectsMediaDataInRealTime = true
        if (!writer.canAddInput(video)) return null.also { fail(take, null) }
        writer.addInput(video)
        val audio = if (take.audio) audioWriterInput()?.takeIf { writer.canAddInput(it) } else null
        audio?.let(writer::addInput)
        if (!writer.startWriting()) return null.also { fail(take, writer.error) }
        writer.startSessionAtSourceTime(time)
        take.startTime = time
        take.writer = writer
        take.videoInput = video
        take.audioInput = audio
        take.callbacks.onStarted()
        return writer
    }

    private fun audioWriterInput(): AVAssetWriterInput? {
        val settings = audioOutput.recommendedAudioSettingsForAssetWriterWithOutputFileType(AVFileTypeQuickTimeMovie)
        if (settings == null) {
            Logger.w(tag = TAG) { "No audio settings: recording without sound" }
            return null
        }
        return AVAssetWriterInput.assetWriterInputWithMediaType(AVMediaTypeAudio, settings).apply { expectsMediaDataInRealTime = true }
    }

    private fun fail(take: Take, error: NSError?) {
        Logger.e(tag = TAG) { "Writer failed: ${error?.localizedDescription}" }
        this.take = null
        deliver(false)
        take.callbacks.onFinished(take.url, false, error)
    }

    private fun finish(take: Take) {
        this.take = null
        deliver(false)
        val writer = take.writer
        val end = take.lastVideoTime
        val start = take.startTime
        // One frame makes a zero-length movie.
        if (writer == null || end == null || start == null || CMTimeCompare(end, start) <= 0 || writer.status != AVAssetWriterStatusWriting) {
            if (writer != null) {
                Logger.e(tag = TAG) {
                    "Take unusable: status=${writer.status} error=${writer.error?.localizedDescription} " +
                        "firstVideo=${start?.seconds()} lastVideo=${end?.seconds()} firstAudio=${take.firstAudioTime?.seconds()}"
                }
                if (writer.status == AVAssetWriterStatusWriting) writer.cancelWriting()
            }
            take.callbacks.onFinished(take.url, false, writer?.error)
            return
        }
        take.videoInput?.markAsFinished()
        take.audioInput?.markAsFinished()
        writer.endSessionAtSourceTime(end)
        writer.finishWritingWithCompletionHandler {
            val completed = writer.status == AVAssetWriterStatusCompleted
            if (!completed) Logger.e(tag = TAG) { "Finish failed: status=${writer.status} error=${writer.error?.localizedDescription}" }
            else Logger.i(tag = TAG) {
                "Finished: firstVideo=${start.seconds()} lastVideo=${end.seconds()} firstAudio=${take.firstAudioTime?.seconds()} tracks=${describeTracks(take.url)}"
            }
            take.callbacks.onFinished(take.url, completed, writer.error)
        }
    }
}

private const val TAG = "VideoRecorder"

private fun CValue<CMTime>.seconds() = CMTimeGetSeconds(this)

private fun describeTracks(url: NSURL) = AVURLAsset.URLAssetWithURL(url, null).tracks.joinToString { track ->
    track as AVAssetTrack
    track.timeRange.useContents { "${track.mediaType} start=${start.value}/${start.timescale} duration=${duration.value}/${duration.timescale}" }
}

package id.homebase.core.audio

import co.touchlab.kermit.Logger
import java.io.ByteArrayOutputStream
import java.io.File
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

class JvmAudioRecorder : AudioRecorder {
    private var line: TargetDataLine? = null
    private var audioFileName: String? = null
    private var recordingThread: Thread? = null
    @Volatile
    private var isRecording = false

    override fun getAudioFileExtension(): String {
        return "wav"
    }

    override fun startRecording(fileName: String) {
        audioFileName = fileName
        Logger.d(tag = TAG) { "Starting recording to: $fileName" }

        try {
            // Find a suitable audio format
            val format = findSupportedFormat()
                ?: throw IllegalStateException("No supported audio input format found")
            Logger.d(tag = TAG) { "Using format: ${format.sampleRate}Hz, ${format.channels} channel(s), ${format.sampleSizeInBits} bit" }

            val bufferSize = (format.sampleRate * format.frameSize).toInt()
            line = openInputLine(format, bufferSize)

            line?.start()
            Logger.d(tag = TAG) { "Started line - isActive: ${line?.isActive}, isOpen: ${line?.isOpen}" }

            isRecording = true

            // Run recording in background thread with manual read loop
            recordingThread = Thread {
                try {
                    Logger.d(tag = TAG) { "Recording thread started" }

                    val buffer = ByteArray(bufferSize / 5) // Read in smaller chunks
                    val outputStream = ByteArrayOutputStream()
                    var totalBytesRead = 0
                    var emptyReads = 0

                    while (isRecording) {
                        val bytesRead = line?.read(buffer, 0, buffer.size) ?: 0

                        if (bytesRead > 0) {
                            outputStream.write(buffer, 0, bytesRead)
                            totalBytesRead += bytesRead

                            // Log every second of audio captured
                            if (totalBytesRead % bufferSize < buffer.size) {
                                Logger.d(tag = TAG) { "Captured ${totalBytesRead / format.frameSize / format.sampleRate}s of audio (${totalBytesRead} bytes)" }
                            }
                            emptyReads = 0
                        } else {
                            emptyReads++
                            if (emptyReads % 100 == 0) {
                                Logger.w(tag = TAG) { "No data read from microphone after $emptyReads attempts" }
                            }
                        }

                        // Small sleep to prevent busy loop
                        Thread.sleep(10)
                    }

                    Logger.d(tag = TAG) { "Recording stopped. Total bytes captured: $totalBytesRead" }

                    // Write to file
                    if (totalBytesRead > 0) {
                        val audioData = outputStream.toByteArray()
                        val audioInputStream = AudioInputStream(
                            audioData.inputStream(),
                            format,
                            (audioData.size / format.frameSize).toLong()
                        )
                        AudioSystem.write(audioInputStream, AudioFileFormat.Type.WAVE, File(fileName))
                        Logger.d(tag = TAG) { "Successfully wrote ${audioData.size} bytes to $fileName" }
                    } else {
                        Logger.e(tag = TAG) { "No audio data captured! File will be empty." }
                    }
                } catch (e: Exception) {
                    Logger.e(
                        throwable = e,
                        tag = TAG
                    ) { "Error in recording thread" }
                }
            }.apply {
                name = "AudioRecorderThread"
                start()
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Failed to start recording" }
            throw e
        }
    }

    override fun stopRecording(): String? {
        Logger.d(tag = TAG) { "Stopping recording" }

        isRecording = false

        try {
            // Wait for recording thread to finish
            recordingThread?.join(5000) // Wait max 5 seconds

            line?.stop()
            Logger.d(tag = TAG) { "Line stopped" }

            line?.drain()
            Logger.d(tag = TAG) { "Line drained" }

            line?.close()
            Logger.d(tag = TAG) { "Line closed" }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Error stopping recording" }
        }

        return audioFileName
    }

    private fun findSupportedFormat(): AudioFormat? {
        // Preferred formats in order of preference
        val formats = listOf(
            AudioFormat(44100.0f, 16, 1, true, false), // mono, 44.1kHz
            AudioFormat(48000.0f, 16, 1, true, false), // mono, 48kHz
            AudioFormat(16000.0f, 16, 1, true, false), // mono, 16kHz
            AudioFormat(44100.0f, 16, 2, true, false), // stereo, 44.1kHz
            AudioFormat(8000.0f, 16, 1, true, false),  // mono, 8kHz (lower quality fallback)
        )

        for (format in formats) {
            val info = DataLine.Info(TargetDataLine::class.java, format)
            if (AudioSystem.isLineSupported(info)) {
                Logger.d(tag = TAG) { "Found supported format: ${format.sampleRate}Hz, ${format.channels}ch" }
                return format
            }
        }

        Logger.e(tag = TAG) { "No supported format found!" }
        return null
    }

    // The mixer-less line is the OS default input (macOS "Default Audio Device", Windows "Primary Sound Capture
    // Driver"), re-read on every open, so it follows the input chosen in the system's sound settings.
    private fun openInputLine(format: AudioFormat, bufferSize: Int): TargetDataLine {
        val info = DataLine.Info(TargetDataLine::class.java, format)
        val default = runCatching { (AudioSystem.getLine(info) as TargetDataLine).apply { open(format, bufferSize) } }
        default.getOrNull()?.let {
            Logger.d(tag = TAG) { "Recording from the system default input" }
            return it
        }
        Logger.w(throwable = default.exceptionOrNull(), tag = TAG) { "System default input won't open; trying each input" }
        for (mixerInfo in AudioSystem.getMixerInfo()) {
            val mixer = AudioSystem.getMixer(mixerInfo)
            if (!mixer.isLineSupported(info)) continue
            val line = runCatching { (mixer.getLine(info) as TargetDataLine).apply { open(format, bufferSize) } }.getOrNull()
            if (line != null) {
                Logger.d(tag = TAG) { "Recording from ${mixerInfo.name}" }
                return line
            }
        }
        throw IllegalStateException("No audio input device could be opened", default.exceptionOrNull())
    }

    companion object {
        const val TAG = "JvmAudioRecorder"
    }
}
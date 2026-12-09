package id.homebase.core.audio

import co.touchlab.kermit.Logger
import java.io.ByteArrayOutputStream
import java.io.File
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.Line
import javax.sound.sampled.LineUnavailableException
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

    override suspend fun startRecording(fileName: String) {
        audioFileName = fileName
        Logger.d(tag = TAG) { "Starting recording to: $fileName" }

        try {
            val opened = openInputLine()
            line = opened
            val format = opened.format
            val bufferSize = oneSecondBuffer(format)
            Logger.d(tag = TAG) { "Using format: ${format.sampleRate}Hz, ${format.channels} channel(s), ${format.sampleSizeInBits} bit" }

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

    // The JDK lists the OS default input first ("Default Audio Device", "Primary Sound Capture Driver"), resolved per open.
    private fun openInputLine(): TargetDataLine {
        val inputs = AudioSystem.getMixerInfo().filter {
            AudioSystem.getMixer(it).isLineSupported(Line.Info(TargetDataLine::class.java))
        }
        if (inputs.isEmpty()) throw NoMicrophoneException()
        var firstError: Exception? = null
        for ((index, mixerInfo) in inputs.withIndex()) {
            if (index == 1) Logger.w(throwable = firstError, tag = TAG) { "${inputs[0].name} won't open; trying each input" }
            val mixer = AudioSystem.getMixer(mixerInfo)
            for (format in PREFERRED_FORMATS) {
                try {
                    val line = mixer.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine
                    line.open(format, oneSecondBuffer(format))
                    Logger.d(tag = TAG) { "Recording from ${mixerInfo.name}" }
                    return line
                } catch (e: LineUnavailableException) {
                    firstError = firstError ?: e
                } catch (e: IllegalArgumentException) {
                    firstError = firstError ?: e
                }
            }
        }
        throw IllegalStateException("No audio input device could be opened", firstError)
    }

    private fun oneSecondBuffer(format: AudioFormat) = (format.sampleRate * format.frameSize).toInt()

    companion object {
        const val TAG = "JvmAudioRecorder"
        private val PREFERRED_FORMATS = listOf(
            AudioFormat(44100.0f, 16, 1, true, false),
            AudioFormat(48000.0f, 16, 1, true, false),
            AudioFormat(16000.0f, 16, 1, true, false),
            AudioFormat(44100.0f, 16, 2, true, false),
            AudioFormat(8000.0f, 16, 1, true, false),
        )
    }
}

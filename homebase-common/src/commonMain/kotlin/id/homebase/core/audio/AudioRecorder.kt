package id.homebase.core.audio

interface AudioRecorder {

    fun getAudioFileExtension(): String
    /**
     * Records from the OS default input (the one selected in sound settings); another input only if that won't open.
     * @throws MicrophoneBlockedException the browser refused the mic (Android and iOS ask before recording starts)
     * @throws NoMicrophoneException no input to record from (web and desktop)
     */
    suspend fun startRecording(fileName: String)
    fun stopRecording(): String?
}

class MicrophoneBlockedException(cause: Throwable? = null) : Exception("Microphone access was refused", cause)

class NoMicrophoneException(cause: Throwable? = null) : Exception("No microphone to record from", cause)

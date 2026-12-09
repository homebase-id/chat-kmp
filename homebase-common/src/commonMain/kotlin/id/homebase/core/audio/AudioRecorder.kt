package id.homebase.core.audio

interface AudioRecorder {

    fun getAudioFileExtension(): String
    /**
     * Records from the OS default input (the one selected in sound settings); another input only if that won't open.
     * Throws [MicrophoneBlockedException] when the user or the browser refused the microphone, [NoMicrophoneException]
     * when there is no input to record from.
     */
    suspend fun startRecording(fileName: String)
    fun stopRecording(): String?
}

class MicrophoneBlockedException(cause: Throwable? = null) : Exception("Microphone access was refused", cause)

class NoMicrophoneException(cause: Throwable? = null) : Exception("No microphone to record from", cause)

package id.homebase.core.audio

interface AudioRecorder {

    fun getAudioFileExtension(): String
    /** Records from the OS default input (the one selected in sound settings); another input only if that won't open. */
    fun startRecording(fileName: String)
    fun stopRecording(): String?
}
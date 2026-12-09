package id.homebase.core.audio

interface AudioRecorder {

    fun getAudioFileExtension(): String
    /** Records from the input the user selected in the OS sound settings. */
    fun startRecording(fileName: String)
    fun stopRecording(): String?
}
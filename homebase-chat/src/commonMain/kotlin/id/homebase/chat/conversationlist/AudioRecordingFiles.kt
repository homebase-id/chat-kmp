package id.homebase.chat.conversationlist

/**
 * A path where [id.homebase.core.audio.AudioRecorder.startRecording] can write [fileName]: writable, in a folder
 * that exists or that the recorder creates, and readable by `platformFileFromPath` once the recording stops.
 * A path rather than a PlatformFile, because a web PlatformFile can't be written after it's made.
 */
expect fun newRecordingPath(fileName: String): String

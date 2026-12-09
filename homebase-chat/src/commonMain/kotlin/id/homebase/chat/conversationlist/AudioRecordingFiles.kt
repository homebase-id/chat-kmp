package id.homebase.chat.conversationlist

// A web PlatformFile can't be written after it's made, so a recording is a path until it's finished.
expect fun newRecordingPath(fileName: String): String

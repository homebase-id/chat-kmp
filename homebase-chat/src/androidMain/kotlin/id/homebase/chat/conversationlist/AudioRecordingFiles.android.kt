package id.homebase.chat.conversationlist

import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.filesDir

actual fun newRecordingPath(fileName: String): String =
    PlatformFile(FileKit.filesDir, fileName).toString()

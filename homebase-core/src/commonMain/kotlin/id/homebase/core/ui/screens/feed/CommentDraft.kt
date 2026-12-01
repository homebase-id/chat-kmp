package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import io.github.vinceglb.filekit.PlatformFile

// Held by the caller when the composer can be disposed under an unsent draft.
class CommentDraft {
    var field by mutableStateOf(TextFieldValue())
    var pickedImage by mutableStateOf<PlatformFile?>(null)
}

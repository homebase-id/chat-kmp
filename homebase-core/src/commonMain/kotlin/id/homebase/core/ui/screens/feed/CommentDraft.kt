package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.core.util.applyDefaultStyling
import io.github.vinceglb.filekit.PlatformFile

// Held by the caller when the composer can be disposed under an unsent draft.
class CommentDraft {
    val field = RichTextState().applyDefaultStyling()
    var pickedImage by mutableStateOf<PlatformFile?>(null)
}

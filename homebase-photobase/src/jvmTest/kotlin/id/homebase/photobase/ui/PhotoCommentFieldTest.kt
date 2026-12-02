package id.homebase.photobase.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.photobase.social.PhotoComment
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class PhotoCommentFieldTest {
    private fun comment() = PhotoComment(Uuid.random(), Uuid.random(), senderOdinId = null, body = "nice", userDateMs = 0, versionTag = Uuid.random())

    @Test
    fun startingAnEditFocusesTheField() = runComposeUiTest {
        val draft = PhotoCommentDraft()
        setContent { PhotoCommentField(Uuid.random(), draft, {}, {}) }
        onNode(hasSetTextAction()).assertIsNotFocused()

        draft.edit(comment())
        waitForIdle()
        onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun aDraftAlreadyMidEditDoesNotTakeTheFocus() = runComposeUiTest {
        val editing = PhotoCommentDraft().apply { edit(comment()) }
        val draft = mutableStateOf(PhotoCommentDraft())
        setContent { PhotoCommentField(Uuid.random(), draft.value, {}, {}) }

        draft.value = editing
        waitForIdle()
        onNode(hasSetTextAction()).assertIsNotFocused()
    }
}

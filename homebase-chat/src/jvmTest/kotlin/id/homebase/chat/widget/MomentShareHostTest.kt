package id.homebase.chat.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.moments.MomentPicks
import id.homebase.chat.moments.MomentShareViewModel
import id.homebase.chat.moments.MomentSourceGone
import id.homebase.core.contacts.ContactUiModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class MomentShareHostTest {
    private val anna = RecipientModel.Contact(ContactUiModel(Uuid.random(), OdinId("anna.test"), "Anna", "A"))

    @Test
    fun aLongSharedCaptionWithEmojiCanBeEdited() = runComposeUiTest {
        val viewModel = MomentShareViewModel(flowOf(emptyList()), { _, _, _ -> }, CoroutineScope(Dispatchers.Unconfined))
        setContent { MaterialTheme { MomentShareHost(viewModel, remember { SnackbarHostState() }, onShared = {}) } }
        val caption = "\uD83D\uDE00".repeat(20) + "a".repeat(260)
        runOnIdle {
            viewModel.open(MomentPicks(listOf("image/jpeg"), description = caption) { emptyList() })
            viewModel.choose(anna)
        }
        val field = onNodeWithTag("momentShareDescription")
        field.assertTextContains(caption)

        field.performTextReplacement(caption.dropLast(1))

        field.assertTextContains(caption.dropLast(1))
    }

    @Test
    fun aShareWaitingBehindAFailedOneOpensInASheetOfItsOwn() = runSkikoComposeUiTest(size = Size(400f, 800f)) {
        val viewModel = MomentShareViewModel(flowOf(emptyList()), { _, _, _ -> throw MomentSourceGone() }, CoroutineScope(Dispatchers.Unconfined))
        setContent { MaterialTheme { MomentShareHost(viewModel, remember { SnackbarHostState() }, onShared = {}) } }
        runOnIdle {
            viewModel.open(MomentPicks(listOf("image/jpeg")) { emptyList() })
            viewModel.choose(anna)
            viewModel.share("")
        }
        val waiting = CoroutineScope(Dispatchers.Main.immediate).launch {
            viewModel.openInstead { MomentPicks(listOf("image/jpeg")) { emptyList() } }
        }
        onNodeWithTag("momentShareFailure").assertIsDisplayed()

        onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(timeoutMillis = 5_000) { waiting.isCompleted }
        waitForIdle()

        onNodeWithText("Share as a moment in").assertIsDisplayed()
    }

    @Test
    fun anEditedCaptionStaysWhenAnotherChatIsPicked() = runComposeUiTest {
        val viewModel = MomentShareViewModel(flowOf(emptyList()), { _, _, _ -> }, CoroutineScope(Dispatchers.Unconfined))
        setContent { MaterialTheme { MomentShareHost(viewModel, remember { SnackbarHostState() }, onShared = {}) } }
        runOnIdle {
            viewModel.open(MomentPicks(listOf("image/jpeg"), description = "Kyoto, secret trip") { emptyList() })
            viewModel.choose(anna)
        }
        onNodeWithTag("momentShareDescription").performTextReplacement("Kyoto")

        runOnIdle { viewModel.choose(null) }
        waitForIdle()
        runOnIdle { viewModel.choose(anna) }

        onNodeWithTag("momentShareDescription").assertTextContains("Kyoto")
    }
}

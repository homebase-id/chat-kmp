package id.homebase.chat.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.moments.MomentPicks
import id.homebase.chat.moments.MomentShareViewModel
import id.homebase.core.contacts.ContactUiModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class MomentShareHostTest {
    @Test
    fun aLongSharedCaptionWithEmojiCanBeEdited() = runComposeUiTest {
        val viewModel = MomentShareViewModel(flowOf(emptyList()), { _, _, _ -> }, CoroutineScope(Dispatchers.Unconfined))
        setContent { MaterialTheme { MomentShareHost(viewModel, remember { SnackbarHostState() }, onShared = {}) } }
        val caption = "\uD83D\uDE00".repeat(20) + "a".repeat(260)
        runOnIdle {
            viewModel.open(MomentPicks(listOf("image/jpeg"), description = caption) { emptyList() })
            viewModel.choose(RecipientModel.Contact(ContactUiModel(Uuid.random(), OdinId("anna.test"), "Anna", "A")))
        }
        val field = onNodeWithTag("momentShareDescription")
        field.assertTextContains(caption)

        field.performTextReplacement(caption.dropLast(1))

        field.assertTextContains(caption.dropLast(1))
    }
}

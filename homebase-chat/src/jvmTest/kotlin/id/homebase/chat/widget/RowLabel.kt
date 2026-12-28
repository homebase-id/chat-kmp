package id.homebase.chat.widget

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.chat.data.ConversationUiModel

@OptIn(ExperimentalTestApi::class)
internal fun labelOf(conversation: ConversationUiModel): ContentLabel? {
    var label: ContentLabel? = null
    runComposeUiTest {
        setContent { label = conversation.rowLabel() }
        waitForIdle()
    }
    return label
}

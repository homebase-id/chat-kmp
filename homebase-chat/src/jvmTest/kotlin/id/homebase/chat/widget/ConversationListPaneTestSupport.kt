package id.homebase.chat.widget

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import id.homebase.api.common.OdinId
import id.homebase.chat.archivedconversations.ArchivedConversationsUiState
import id.homebase.chat.conversationlist.ConversationListUiState
import id.homebase.chat.data.conversation
import id.homebase.chat.data.textMessageHere
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.core.avatars.ConversationAvatarModel
import id.homebase.core.ui.theme.HomebaseTheme
import org.koin.compose.KoinIsolatedContext

internal fun conversationRow(name: String, pinned: Boolean = false) = EnrichedConversationUiModel(
    conversation = conversation(latestMs = 1_700_000_000_000, isGroup = true, participants = listOf(OdinId("sam.demo.rocks"))).copy(
        name = name,
        newestMessage = textMessageHere("hi"),
        avatarInitials = name.take(2),
        avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback, isGroup = true),
        isPinned = pinned,
    ),
    participants = emptyList(),
    missingConnections = emptyList(),
)

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.setConversationListPane(
    search: TextFieldState,
    archived: () -> ArchivedConversationsUiState = { ArchivedConversationsUiState() },
    state: () -> ConversationListUiState,
) {
    setContent {
        KoinIsolatedContext(OfflineAvatarKoin) {
            HomebaseTheme(darkTheme = false) {
                ConversationListPane(
                    uiState = state(),
                    searchTextState = search,
                    archivedUiState = archived(),
                    onProfileClick = {},
                    onUiAction = {},
                )
            }
        }
    }
    waitForIdle()
}

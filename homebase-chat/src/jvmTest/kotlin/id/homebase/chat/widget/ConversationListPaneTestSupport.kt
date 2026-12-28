package id.homebase.chat.widget

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.ConversationListUiState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.textMessageHere
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.core.avatars.ConversationAvatarModel
import id.homebase.core.ui.theme.HomebaseTheme
import org.koin.compose.KoinIsolatedContext
import kotlin.time.Instant
import kotlin.uuid.Uuid

internal fun conversationRow(name: String, pinned: Boolean = false) = EnrichedConversationUiModel(
    conversation = ConversationUiModel(
        id = Uuid.random(),
        name = name,
        newestMessage = textMessageHere("hi"),
        latestMessageTimestamp = Instant.fromEpochMilliseconds(1_700_000_000_000),
        unreadCount = 0,
        unreadMentionCount = 0,
        avatarInitials = name.take(2),
        avatarTiny = null,
        lastRead = Instant.fromEpochMilliseconds(0),
        avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback, isGroup = true),
        admins = emptySet(),
        isGroup = true,
        isPinned = pinned,
        participants = listOf(OdinId("sam.demo.rocks")),
    ),
    participants = emptyList(),
    missingConnections = emptyList(),
)

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.setConversationListPane(search: TextFieldState, state: () -> ConversationListUiState) {
    setContent {
        KoinIsolatedContext(OfflineAvatarKoin) {
            HomebaseTheme(darkTheme = false) {
                ConversationListPane(
                    uiState = state(),
                    searchTextState = search,
                    onProfileClick = {},
                    onUiAction = {},
                )
            }
        }
    }
    waitForIdle()
}

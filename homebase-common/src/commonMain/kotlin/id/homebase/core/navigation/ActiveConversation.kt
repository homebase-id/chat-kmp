package id.homebase.core.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.uuid.Uuid

object ActiveConversation {
    private val _conversation = MutableStateFlow<Uuid?>(null)
    val conversation: StateFlow<Uuid?> = _conversation.asStateFlow()

    // Chats is the app in front: its list, a conversation, or a screen or pane opened from them.
    private val _chatsInFront = MutableStateFlow(false)
    val chatsInFront: StateFlow<Boolean> = _chatsInFront.asStateFlow()

    fun selectConversation(conversationId: Uuid?) {
        _conversation.value = conversationId
    }

    fun setChatsInFront(inFront: Boolean) {
        _chatsInFront.value = inFront
    }
}

package id.homebase.chat.conversationlist

import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.common.OdinId
import id.homebase.chat.services.ChatMessageActionServiceTestFixture
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.viewonce.VO_OWNER
import id.homebase.chat.viewonce.ViewOnceActions
import id.homebase.chat.viewonce.ViewOnceFakeServer
import id.homebase.core.util.AlbumSaver
import id.homebase.core.util.isMobile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope

/** The real handler on a fake server. Its stream isn't built, which needs the whole sync stack, and saving fails. */
internal suspend fun mediaDownloadHandler(
    scope: TestScope,
    fixture: ChatMessageActionServiceTestFixture,
    messages: MutableStateFlow<MessageListUiState>,
    server: ViewOnceFakeServer? = null,
    localStore: LocalAttachmentContextStore? = null,
    sendEvent: (ConversationListUiEvent) -> Unit = {},
    onMobile: () -> Boolean = { isMobile() },
): MediaDownloadHandler {
    val files = server ?: ViewOnceFakeServer().start()
    val service = fixture.build(scope = scope)
    val owner = OwnerSession(
        odinId = OdinId(VO_OWNER), displayName = null, firstName = null, surName = null,
        profileImageFileId = null, profileImageFileKey = null, profileImagePreviewThumbnail = null, status = null,
    )
    return MediaDownloadHandler(
        scope = scope.backgroundScope,
        uiState = MutableStateFlow(ConversationListUiState(ownerSession = owner)),
        messagesUiState = messages,
        payloadReader = files.payloadReader,
        fileOperationsProvider = files.fileOps,
        chatMessageActionService = service,
        viewOnceActions = ViewOnceActions(service, fixture.credentialsManager),
        chatMessageStream = unbuiltStream(),
        localVideoContextStore = localStore ?: LocalAttachmentContextStore(fixture.eventBus, scope.backgroundScope),
        albumSaver = object : AlbumSaver {
            override suspend fun target(name: String, asked: Boolean) = error("nothing is saved here")
        },
        sendEvent = sendEvent,
        dispatch = {},
        onMobile = onMobile,
    )
}

private fun unbuiltStream(): ChatMessageStream {
    val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
    return (field.get(null) as sun.misc.Unsafe).allocateInstance(ChatMessageStream::class.java) as ChatMessageStream
}

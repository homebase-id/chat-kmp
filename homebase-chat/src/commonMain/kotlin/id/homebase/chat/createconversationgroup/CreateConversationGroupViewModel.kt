package id.homebase.chat.createconversationgroup

import co.touchlab.kermit.Logger
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.util.failureText
import id.homebase.resources.MR
import id.homebase.resources.chat_error_create_conversation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import id.homebase.api.file.FileOperationsProvider
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.MessageAttachmentBuilder
import id.homebase.core.contacts.ContactService
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.PostCreateIntroductionPreflightBus
import id.homebase.core.ui.navigation.Route
import id.homebase.api.file.detectContentTypeFromExtensionOrHint
import io.github.vinceglb.filekit.name
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CreateConversationGroupViewModel(
    savedStateHandle: SavedStateHandle,
    private val contactService: ContactService,
    private val conversationWriterService: ConversationService,
    private val fileOperationsProvider: FileOperationsProvider,
    private val postCreateIntroductionPreflightBus: PostCreateIntroductionPreflightBus,
) : ViewModel() {

    private val route = savedStateHandle.toRoute<Route.CreateConversationGroup>()
    private val contactIds = route.contactIds
    private var isInitialLoad = true

    private val _uiState = MutableStateFlow(CreateConversationGroupUiState())
    val uiState: StateFlow<CreateConversationGroupUiState> = _uiState.asStateFlow()
    val groupNameTextState = TextFieldState()

    init {
        viewModelScope.launch {
            contactService.start()
            contactService.contacts.collect { allContacts ->
                if (isInitialLoad) {
                    val filteredContacts = allContacts
                        .filter { contact ->
                            contactIds.contains(contact.id.toString())
                        }
                        .sortedBy { it.name.uppercase() }
                    _uiState.update { it.copy(contacts = filteredContacts.toPersistentList()) }
                    isInitialLoad = false
                }
            }
        }
        viewModelScope.launch {
            snapshotFlow { groupNameTextState.text.toString() }.collectLatest { groupName ->
                _uiState.update { it.copy(createAllowed = groupName.isNotBlank()) }
            }
        }
    }

    fun onUiAction(action: CreateConversationGroupUiAction) {
        when (action) {
            is CreateConversationGroupUiAction.BackClicked -> _uiState.update { it.copy(uiEvent = CreateConversationGroupUiEvent.Back) }
            is CreateConversationGroupUiAction.CreateGroup -> {
                viewModelScope.launch {
                    try {
                        val name = groupNameTextState.text.toString()
                        val memberOdinIds = uiState.value.contacts.map { it.odinId }
                        if (name.isBlank() || memberOdinIds.size < 2) return@launch

                        _uiState.update { it.copy(isCreatingGroup = true) }

                        val groupImage = uiState.value.groupImage
                        val bundle = if (groupImage != null) {
                            MessageAttachmentBuilder.buildSingle(
                                attachment = AttachmentInput(
                                    filePath = groupImage.toString(),
                                    contentType = detectContentTypeFromExtensionOrHint(groupImage.name),
                                    displayName = groupImage.name
                                ),
                                fileOperationsProvider = fileOperationsProvider,
                                payloadKey = ChatProtocol.ConversationImageKey
                            )
                        } else {
                            null
                        }

                        val conversationId = conversationWriterService.createConversation(
                            recipients = memberOdinIds,
                            title = name,
                            payloadBundle = bundle,
                        ).conversationId
                        // Post-create preflight: signal the conversation list VM so it can
                        // ask the server which recipients are non-Ready and surface the
                        // IntroducePreflight dialog. Best-effort; failure here doesn't
                        // affect group creation. Bus is a StateFlow so this works even
                        // when ConversationListViewModel hasn't yet been constructed
                        // (mobile single-pane: it's created on the next nav stop).
                        postCreateIntroductionPreflightBus.emit(conversationId)
                        sendEvent(CreateConversationGroupUiEvent.LoadConversation(conversationId))
                    } catch (e: Exception) {
                        Logger.w(throwable = e, tag = "CreateConversationGroup") { "create group failed members=${uiState.value.contacts.size}" }
                        sendEvent(CreateConversationGroupUiEvent.ShowErrorMessage(TranslationUtil.getString(MR.string.chat_error_create_conversation, e.failureText())))
                    }
                }
            }

            is CreateConversationGroupUiAction.RemoveClicked -> {
                if (uiState.value.contacts.size <= 2) {
                    _uiState.update { it.copy(uiDialog = CreateConversationGroupUiDialog.RemoveMemberWarning) }
                    return
                }
                _uiState.update {
                    it.copy(uiDialog = CreateConversationGroupUiDialog.RemoveMember(action.contact))
                }
            }

            is CreateConversationGroupUiAction.RemoveMember -> {
                _uiState.update {
                    it.copy(
                        contacts = it.contacts
                            .filterNot { contact -> contact.odinId == action.contact.odinId }
                            .toPersistentList()
                    )
                }
            }

            is CreateConversationGroupUiAction.AddGroupImage -> {
                sendEvent(CreateConversationGroupUiEvent.PickGroupImage)
            }

            is CreateConversationGroupUiAction.RemoveGroupImage -> {
                _uiState.update { it.copy(groupImage = null) }
            }

            is CreateConversationGroupUiAction.AttachGroupImage -> {
                _uiState.update { it.copy(groupImage = action.file) }
            }
        }
    }

    fun eventConsumed() {
        _uiState.update { it.copy(uiEvent = null, uiDialog = null) }
    }

    fun dialogClosed() {
        _uiState.update { it.copy(uiDialog = null) }
    }

    private fun sendEvent(event: CreateConversationGroupUiEvent) {
        _uiState.update { it.copy(uiEvent = event, isCreatingGroup = false) }
    }
}
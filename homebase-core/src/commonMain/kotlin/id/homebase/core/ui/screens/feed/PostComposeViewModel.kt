package id.homebase.core.ui.screens.feed

import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.core.files.toUploadPath
import id.homebase.api.file.contentType
import id.homebase.api.file.resolveContentType
import id.homebase.api.util.isBlobUrl
import io.github.vinceglb.filekit.name
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.common.OdinId
import id.homebase.core.contacts.ContactService
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.video.VideoThumbnailService
import id.homebase.core.ui.navigation.Route
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.conversationlist.revokePlayableUrl
import id.homebase.chat.conversationlist.toPlayableUrl
import id.homebase.core.feed.services.ChannelDefinitionService
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.feed.services.FeedPostSenderService
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostAudience
import id.homebase.core.feed.services.postAcl
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.session.getOrNull
import id.homebase.resources.MR
import id.homebase.resources.feed_compose_channel_public
import id.homebase.resources.feed_compose_post_failed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

private const val TAG = "PostComposeViewModel"

class PostComposeViewModel(
    savedStateHandle: SavedStateHandle,
    private val postSender: FeedPostSenderService,
    private val channelService: ChannelDefinitionService,
    private val credentialsManager: CredentialsManager,
    private val contactService: ContactService,
    private val ownerSession: OwnerSessionRepository,
    private val fileOperationsProvider: FileOperationsProvider,
    identitySession: IdentitySessionScope,
    private val shareContentProcessor: ShareContentProcessor,
) : ViewModel() {

    private var share: SharedContentDescriptor? = null

    private val route = savedStateHandle.toRoute<Route.PostCompose>()

    private val embeddedPost: EmbeddedPost? = route
        .embeddedPostJson?.let { json ->
            runCatching { OdinSystemSerializer.json.decodeFromString<EmbeddedPost>(json) }
                .onFailure { e -> Logger.w(throwable = e, tag = TAG) { "failed to decode embeddedPost" } }
                .getOrNull()
        }

    private val _uiState = MutableStateFlow(PostComposeUiState(embeddedPost = embeddedPost))
    val uiState: StateFlow<PostComposeUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<PostComposeEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<PostComposeEvent> = _events.asSharedFlow()

    init {
        if (route.fromShare) identitySession.getOrNull<PostComposeShareFlowState>()?.consume()?.let { shared ->
            share = shared.share
            onCaptionChange(shared.text)
            addAttachments(shared.attachments)
        }
        loadChannels()
        resolveAuthor()
    }

    // You aren't in your own contacts, so your name comes from your own site data.
    private fun resolveAuthor() {
        viewModelScope.launch {
            val self = credentialsManager.getActiveCredentials()?.domain ?: return@launch
            _uiState.update { it.copy(selfOdinId = self) }
            ownerSession.ownName.collect { name -> _uiState.update { it.copy(selfName = name) } }
        }
        embeddedPost?.authorOdinId?.takeIf { OdinId.isValid(it) }?.let { quoted ->
            viewModelScope.launch {
                namesWithYou(contactService, ownerSession).collect { names ->
                    _uiState.update { it.copy(embeddedAuthorName = names[OdinId(quoted)]) }
                }
            }
        }
    }

    private fun loadChannels() {
        viewModelScope.launch {
            val publicName = TranslationUtil.getString(MR.string.feed_compose_channel_public)
            val publicOption = ChannelOption(FeedProtocol.PublicChannelDriveAlias, publicName)
            channelService.ownChannels.collect { definitions ->
                val others = definitions
                    .mapNotNull { (id, def) ->
                        val uuid = runCatching { Uuid.parse(id) }.getOrNull() ?: return@mapNotNull null
                        if (uuid == FeedProtocol.PublicChannelDriveAlias) null else ChannelOption(uuid, def.name)
                    }
                    .sortedBy { it.name.lowercase() }
                _uiState.update { it.copy(channels = listOf(publicOption) + others) }
            }
        }
    }

    fun selectChannel(id: Uuid) = _uiState.update { it.copy(selectedChannelId = id) }

    fun onCaptionChange(text: String) = _uiState.update { it.copy(caption = text) }

    fun addAttachments(attachments: List<AttachmentPendingFile>) {
        if (attachments.isEmpty()) return
        _uiState.update { it.copy(attachments = it.attachments + attachments) }
        attachments.filterIsInstance<AttachmentPendingFile.FileVideo>().forEach { loadPoster(it) }
    }

    private fun loadPoster(video: AttachmentPendingFile.FileVideo) {
        viewModelScope.launch {
            val url = video.file.toPlayableUrl()
            val poster = try {
                VideoThumbnailService.extractPosterFrame(url)
            } catch (_: Exception) {
                null
            } finally {
                revokePlayableUrl(url)
            } ?: return@launch
            _uiState.update { state ->
                state.copy(
                    attachments = state.attachments.map {
                        if (it is AttachmentPendingFile.FileVideo && it.attachmentId == video.attachmentId) it.copy(thumbnailBytes = poster) else it
                    },
                )
            }
        }
    }

    fun removeAttachment(attachmentId: Uuid) = _uiState.update { state ->
        state.copy(attachments = state.attachments.filterNot { it.attachmentId == attachmentId })
    }

    // createPost has read the attachments into its upload by the time it returns.
    private fun releaseShare() {
        share?.let(shareContentProcessor::cleanup)
        share = null
    }

    override fun onCleared() {
        releaseShare()
    }

    fun submit() {
        val state = _uiState.value
        if (!state.canPost) return
        _uiState.update { it.copy(isPosting = true) }

        viewModelScope.launch {
            try {
                postSender.createPost(
                    channelId = state.selectedChannelId,
                    caption = state.caption,
                    attachments = state.attachments.map { it.toAttachmentInput(fileOperationsProvider) },
                    acl = postAcl(PostAudience.Public),
                    embeddedPost = embeddedPost,
                )
                releaseShare()
                _events.tryEmit(PostComposeEvent.Dismiss)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "createPost failed" }
                _events.tryEmit(PostComposeEvent.ShowSnackbar(TranslationUtil.getString(MR.string.feed_compose_post_failed)))
            } finally {
                _uiState.update { it.copy(isPosting = false) }
            }
        }
    }
}

sealed interface PostComposeEvent {
    data object Dismiss : PostComposeEvent
    data class ShowSnackbar(val message: String) : PostComposeEvent
}

internal suspend fun AttachmentPendingFile.toAttachmentInput(fileOps: FileOperationsProvider): AttachmentInput = when (this) {
    is AttachmentPendingFile.File -> AttachmentInput(
        filePath = file.toUploadPath(fileOps),
        contentType = file.contentType(),
        displayName = file.name,
    )

    is AttachmentPendingFile.FileImage -> AttachmentInput(
        filePath = file.toUploadPath(fileOps),
        contentType = file.contentType(),
        displayName = file.name,
    )

    is AttachmentPendingFile.FileVideo -> AttachmentInput(
        filePath = file.toUploadPath(fileOps),
        contentType = file.contentType(),
        displayName = file.name,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        inputBlobUrl = playablePath?.takeIf { it.isBlobUrl() },
    )

    is AttachmentPendingFile.Gallery -> AttachmentInput(
        filePath = image.file.toUploadPath(fileOps),
        contentType = resolveContentType(image.fileName),
        displayName = image.fileName,
    )

    is AttachmentPendingFile.Audio -> AttachmentInput(
        filePath = audioFile.toUploadPath(fileOps),
        contentType = audioFile.contentType(),
        displayName = audioFile.name,
        waveformFile = waveformFile?.toUploadPath(fileOps),
        audioLengthSeconds = lengthSeconds,
    )
}

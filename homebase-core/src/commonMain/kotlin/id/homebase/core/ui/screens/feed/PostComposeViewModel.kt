package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import co.touchlab.kermit.Logger
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.link.LinkPreview
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.common.OdinId
import id.homebase.core.contacts.ContactService
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.util.markdownToPlainPreview
import id.homebase.api.video.VideoThumbnailService
import id.homebase.core.ui.navigation.Route
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.widget.ComposerLinkPreview
import id.homebase.chat.conversationlist.revokePlayableUrl
import id.homebase.chat.conversationlist.toPlayableUrl
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.feed.services.FeedPostSenderService
import id.homebase.core.feed.services.CaptionPreviewCodePoints
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostAudience
import id.homebase.core.feed.services.postAcl
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.util.applyDefaultStyling
import id.homebase.core.util.toMessageMarkdown
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.session.getOrNull
import id.homebase.resources.MR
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

    val caption = RichTextState().applyDefaultStyling()

    // Here, not remembered: a link the user removed must stay removed when the screen moves between pane and dialog.
    val linkPreview = ComposerLinkPreview()

    init {
        if (route.fromShare) identitySession.getOrNull<PostComposeShareFlowState>()?.consume()?.let { shared ->
            share = shared.share
            caption.setText(shared.text)
            addAttachments(shared.attachments)
        }
        viewModelScope.launch {
            // toMarkdown reads span text that isn't snapshot state; annotatedString is what typing changes.
            snapshotFlow { caption.annotatedString.text }
                .collect { _ -> _uiState.update { it.copy(caption = captionDraft(caption.toMessageMarkdown())) } }
        }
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

    fun setLinkPreview(preview: LinkPreview?) = _uiState.update { it.copy(linkPreview = preview) }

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
                    channelId = FeedProtocol.PublicChannelDriveAlias,
                    caption = captionDraft(caption.toMessageMarkdown()),
                    attachments = state.attachments.map { it.toAttachmentInput(fileOperationsProvider) },
                    acl = postAcl(PostAudience.Public),
                    embeddedPost = embeddedPost,
                    linkPreview = state.linkPreview,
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

/** Markdown that is only markers (an empty list item) is no caption. */
internal fun captionDraft(markdown: String): String =
    if (markdownToPlainPreview(markdown, CaptionPreviewCodePoints).isBlank()) "" else markdown

sealed interface PostComposeEvent {
    data object Dismiss : PostComposeEvent
    data class ShowSnackbar(val message: String) : PostComposeEvent
}

@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.webdrop

import kotlinx.coroutines.flow.Flow
import id.homebase.core.config.WEBDROP_MINI_APP
import id.homebase.core.ui.screens.privatedrive.SignInAgainAction
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.api.youauth.AppSession
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.core.config.webDropLabeledDrive
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.webdrop.model.WebDropTtlChoice
import id.homebase.core.webdrop.WebDropProtocol
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "WebDropViewModel"

class WebDropViewModel(
    private val webDropService: WebDropService,
    private val webDropStream: WebDropStream,
    private val webDropPermissionViewModel: ExtendPermissionViewModel,
    private val optionalDriveActivation: OptionalDriveActivation,
    private val webDropShareFlowState: WebDropShareFlowState,
    private val shareContentProcessor: ShareContentProcessor,
    private val webDropSession: AppSession,
    privateDriveOptIn: PrivateDriveOptIn,
) : ViewModel() {

    private val signIn = SignInAgainAction(privateDriveOptIn, viewModelScope) { failed ->
        _uiState.update { it.copy(signInFailed = failed) }
    }
    // Collected by the screen showing now, WebDropScreen or onboarding; kept until one does.
    val openSignIn: Flow<String> = signIn.open

    private var share: SharedContentDescriptor? = null

    // A running create reads its share's files and cleans them up itself; the sheet only lets go of them.
    private fun releaseShare() {
        if (!_uiState.value.isCreating) share?.let(shareContentProcessor::cleanup)
        share = null
    }

    private val _uiState = MutableStateFlow(WebDropUiState())
    val uiState: StateFlow<WebDropUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<WebDropUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<WebDropUiEvent> = _events.asSharedFlow()

    /** The dialog host; the onboarding screen renders this VM's dialog. */
    val extendPermissionViewModel: ExtendPermissionViewModel
        get() = webDropPermissionViewModel

    // Collected only while the screen is started: a WebDrop entry kept alive below the top would take the files first.
    suspend fun receiveSharedFiles() {
        webDropShareFlowState.pending.filterNotNull().collect {
            val shared = webDropShareFlowState.consume() ?: return@collect
            releaseShare()
            share = shared.share
            _uiState.update { it.copy(composeOpen = true, pickedFiles = shared.files, createdUrl = null, error = null) }
        }
    }

    init {
        addCloseable(webDropPermissionViewModel)
        viewModelScope.launch { webDropSession.needsSetUp.collect { needs -> _uiState.update { it.copy(needsSetUp = needs) } } }
        viewModelScope.launch {
            optionalDriveActivation.isActivatedFlow(webDropLabeledDrive).collect { activated ->
                _uiState.update { it.copy(driveActivated = activated) }
            }
        }

        // The owner approves the drive in a browser; mount when the grant lands rather than
        // making the user tap again.
        viewModelScope.launch {
            webDropPermissionViewModel.permissionsGranted.filter { it }.collect {
                // Only once the user asked: the check is on WebDrop's own registration, granted whenever it's installed.
                if (_uiState.value.setupInitiated && _uiState.value.driveActivated != true) {
                    optionalDriveActivation.activate(webDropLabeledDrive)
                }
                _uiState.update { it.copy(setupInitiated = false) }
            }
        }

        // Covers all three cancel paths of the dialog so navigating back does not re-prompt.
        viewModelScope.launch {
            webDropPermissionViewModel.uiState
                .filter { it is ExtendPermissionUiState.Dismissed }
                .collect { _uiState.update { s -> s.copy(setupInitiated = false) } }
        }

        viewModelScope.launch {
            webDropStream.drops.collect { drops ->
                _uiState.update { it.copy(drops = drops) }
            }
        }
        viewModelScope.launch {
            webDropStream.isLoaded.collect { loaded ->
                _uiState.update { it.copy(isLoaded = loaded) }
            }
        }

        webDropStream.start()
    }

    fun onAction(action: WebDropUiAction) {
        when (action) {
            WebDropUiAction.OpenCompose ->
                _uiState.update { it.copy(composeOpen = true, createdUrl = null, error = null) }

            WebDropUiAction.SetupClicked -> viewModelScope.launch {
                // Also a stored sign-in a locked start couldn't read yet.
                if (!webDropSession.ready()) {
                    // WebDrop's own Set up first; its sign-in carries this setup on.
                    signIn.setUp(WEBDROP_MINI_APP, webDropSession) { onAction(WebDropUiAction.SetupClicked) }
                    return@launch
                }
                if (webDropPermissionViewModel.permissionsGranted.value) {
                    // No false->true edge will reach the init collector; mount directly.
                    optionalDriveActivation.activate(webDropLabeledDrive)
                } else {
                    _uiState.update { it.copy(setupInitiated = true) }
                    webDropPermissionViewModel.recheckPermissions()
                }
            }

            WebDropUiAction.SetUp -> signIn.setUp(WEBDROP_MINI_APP, webDropSession)

            WebDropUiAction.DismissOnboardingClicked -> {
                signIn.cancelSetUp()
                _uiState.update { it.copy(setupInitiated = false) }
                _events.tryEmit(WebDropUiEvent.CloseOnboarding)
            }

            is WebDropUiAction.FilesPicked -> _uiState.update { state ->
                val merged = (state.pickedFiles + action.files).distinctBy { it.path }
                if (merged.size > WebDropProtocol.MaxFilesPerDrop) {
                    state.copy(error = WebDropError.TooManyFiles)
                } else {
                    state.copy(pickedFiles = merged, error = null)
                }
            }

            is WebDropUiAction.RemovePickedFile -> _uiState.update { state ->
                state.copy(pickedFiles = state.pickedFiles.filterNot { it.path == action.path })
            }

            is WebDropUiAction.TtlChosen ->
                _uiState.update { it.copy(ttlChoice = action.choice) }

            WebDropUiAction.ToggleIntroSection ->
                _uiState.update { it.copy(introExpanded = !it.introExpanded) }

            is WebDropUiAction.RecipientNameChanged ->
                _uiState.update { it.copy(recipientName = action.name) }

            is WebDropUiAction.ConditionToggled -> _uiState.update { state ->
                val next = if (action.id in state.conditions) state.conditions - action.id
                else state.conditions + action.id
                state.copy(conditions = next)
            }

            is WebDropUiAction.ThemeChosen ->
                _uiState.update { it.copy(theme = action.theme) }

            WebDropUiAction.CreateClicked -> createDrop()

            is WebDropUiAction.ViewOnlyToggled ->
                _uiState.update { it.copy(viewOnly = action.enabled) }

            WebDropUiAction.ComposeDismissed -> {
                releaseShare()
                _uiState.update { it.afterComposeDismissed() }
            }

            is WebDropUiAction.CopyLinkClicked ->
                _events.tryEmit(WebDropUiEvent.CopyLink(action.url))

            is WebDropUiAction.ShareClicked ->
                _events.tryEmit(WebDropUiEvent.ShareLink(action.url))

            is WebDropUiAction.RevokeClicked -> revoke(action.dropId)

            is WebDropUiAction.ClearClicked -> clear(action.receiptFileId)
        }
    }

    private fun createDrop() {
        val state = _uiState.value
        if (state.pickedFiles.isEmpty() || state.isCreating) return
        _uiState.update { it.copy(isCreating = true, error = null) }

        val request = state.toCreateRequest()
        val sending = share

        viewModelScope.launch {
            webDropService.createDrop(
                request.files, request.ttlChoice, request.intro, request.theme, request.viewOnly,
            )
                .onSuccess { created ->
                    sending?.let(shareContentProcessor::cleanup)
                    if (share === sending) share = null
                    _uiState.update { it.copy(isCreating = false, createdUrl = created.url) }
                    webDropStream.loadAll()
                    _events.tryEmit(WebDropUiEvent.ShareLink(created.url))
                }
                .onFailure { e ->
                    if (share !== sending) sending?.let(shareContentProcessor::cleanup)
                    if (e is WebDropSourceReadException) {
                        // Name the file and clear it from the pick list - the path is dead, so
                        // "pick it again" is the only way forward (#1420).
                        _uiState.update { state ->
                            state.copy(
                                isCreating = false,
                                error = WebDropError.SourceUnreadable(e.fileName),
                                pickedFiles = state.pickedFiles.filterNot { it.path == e.filePath },
                            )
                        }
                    } else {
                        _uiState.update { it.copy(isCreating = false, error = WebDropError.CreateFailed) }
                    }
                }
        }
    }

    override fun onCleared() {
        releaseShare()
    }

    private fun revoke(dropId: Uuid) {
        val row = _uiState.value.drops.firstOrNull { it.dropId == dropId } ?: return
        val dropFileId = row.dropFileId ?: return
        viewModelScope.launch {
            if (webDropService.revoke(dropFileId)) {
                webDropStream.removeOptimistic(dropId)
            } else {
                Logger.e(tag = TAG) { "revoke failed for drop ${row.dropId}" }
            }
        }
    }

    private fun clear(receiptFileId: Uuid) {
        viewModelScope.launch {
            if (webDropService.clear(receiptFileId)) {
                webDropStream.clearOptimistic(receiptFileId)
            }
        }
    }

}

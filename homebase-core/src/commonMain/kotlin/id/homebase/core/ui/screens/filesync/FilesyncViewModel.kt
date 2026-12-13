package id.homebase.core.ui.screens.filesync

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import id.homebase.core.config.FILESYNC_MINI_APP
import id.homebase.api.youauth.AppSession
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.isMissingDriveKey
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.core.privatedrive.FilesyncPrivateDrive
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid


private const val TAG = "FilesyncViewModel"
private const val ARCHIVE_FALLBACK_NAME = "Filesync"
private val FOLDER_REFRESH_DEBOUNCE = 500.milliseconds
// Long enough for an outbox sending a batch to finish it, short enough to read as the answer.
private val PEER_RESULTS_QUIET = 2.seconds

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class FilesyncViewModel(
    private val repository: FilesyncRepository,
    private val uploadQueue: FilesyncUploadQueue,
    private val editor: FilesyncEditor,
    val extendPermissionViewModel: ExtendPermissionViewModel,
    private val eventBus: EventBus,
    private val webDropShareFlowState: WebDropShareFlowState,
    private val filesyncShareFlowState: FilesyncShareFlowState,
    private val shareContentProcessor: ShareContentProcessor,
    private val privateDriveOptIn: PrivateDriveOptIn,
    filesyncSession: AppSession,
    private val discussions: FilesyncDiscussions,
    filesyncSharing: FilesyncSharing,
    sharingSetup: FilesyncSharingSetup,
    shareMessages: FilesyncShareMessages,
    peerSends: FilesyncPeerSends,
    writeScope: CoroutineScope,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        FilesyncUiState(
            path = listOf(FilesyncCrumb(FilesyncProtocol.RootNodeId, null)),
            privateDrive = privateDriveOptIn.currentState(FilesyncPrivateDrive),
        )
    )
    val uiState: StateFlow<FilesyncUiState> = _uiState.asStateFlow()

    val uploads: StateFlow<List<FilesyncUpload>> = uploadQueue.uploads

    val search = TextFieldState()

    val commentDraft = TextFieldState()

    // Buffered so a download that finishes while the screen is away is still handed off on return.
    private val _events = Channel<FilesyncUiEvent>(Channel.BUFFERED)
    // Queue errors skip the buffer: one raised while another screen was in front was shown there.
    val events: Flow<FilesyncUiEvent> = merge(
        _events.receiveAsFlow(),
        uploadQueue.errors,
    )

    // The incoming share whose files the folder picker holds, until they are copied for upload or dismissed.
    private var incomingShare: SharedContentDescriptor? = null

    private fun releaseIncomingShare() {
        incomingShare?.let(shareContentProcessor::cleanup)
        incomingShare = null
    }

    override fun onCleared() {
        releaseIncomingShare()
    }

    // Collected only while the screen is started, and once Filesync is installed: onboarding comes first.
    suspend fun receiveSharedFiles() {
        filesyncShareFlowState.pending.filterNotNull().collect {
            _uiState.first { it.installed == true }
            val shared = filesyncShareFlowState.consume() ?: return@collect
            releaseIncomingShare()
            incomingShare = shared.share
            showMoveFolder(FilesyncMovePicker(emptyList(), listOf(FilesyncCrumb(FilesyncProtocol.RootNodeId, null)), incoming = shared.files))
        }
    }

    private var loadJob: Job? = null

    private val missingKey = MissingKeyRead(viewModelScope, { privateDriveOptIn.reread(FilesyncPrivateDrive) }, onOpened = ::loadCurrentFolder)
    private val transfers = FilesyncTransfers(
        viewModelScope,
        repository,
        onTransfer = { change -> _uiState.update { it.copy(transfer = change(it.transfer)) } },
        send = _events::send,
        webDropShareFlowState = webDropShareFlowState,
    )

    private val sharing = FilesyncSharingController(
        viewModelScope,
        filesyncSharing,
        sharingSetup,
        handles = { transfers.handles },
        // A folder's sharing reaches what's in Recently deleted too, so a restore brings it back as it was.
        listFolders = { repository.listFolders(it, includeRemoved = true) },
        tell = shareMessages::send,
        writeScope = writeScope,
        state = { _uiState.value.sharing },
        update = { change -> _uiState.update { it.copy(sharing = change(it.sharing)) } },
        send = _events::send,
    )

    val setUp = AppSetUp(FILESYNC_MINI_APP, filesyncSession, privateDriveOptIn, viewModelScope)

    private var setupPaused = false
    private val sharingAnswers = setOf(FilesyncSharingSetup.REQUESTER, null)

    private var discussionJob: Job? = null
    // In the order asked: a quick add-then-remove must reach the server in that order.
    private val reactionWrites = Mutex()

    init {
        addCloseable(extendPermissionViewModel)
        sharing.start()
        viewModelScope.launch {
            eventBus.events.collect { event ->
                when (event) {
                    // An untagged answer (an older URL) is everyone's, as ExtendPermissionViewModel takes it.
                    is BackendEvent.PermissionsExtensionReturned -> if (event.requester in sharingAnswers) sharing.ownerAnswered(canceled = false)
                    is BackendEvent.PermissionsExtensionCanceled -> if (event.requester in sharingAnswers) sharing.ownerAnswered(canceled = true)
                    else -> Unit
                }
            }
        }
        viewModelScope.launch {
            snapshotFlow { search.text.toString() }.collect { text -> arrange { it.copy(query = text) } }
        }

        viewModelScope.launch {
            // Without Drive's own sign-in its grant can't be checked: onboarding shows, and the server is asked nothing.
            combine(setUp.needsSetUp, setUp.signedIn, ::Pair).flatMapLatest { (needs, signedIn) ->
                when {
                    needs -> {
                        extendPermissionViewModel.forgetVerdict()
                        setupPaused = false
                        _uiState.update { it.copy(installed = false, checkFailed = false, setupInitiated = false) }
                        emptyFlow()
                    }
                    // The stored one is still being read: checking now would only fail.
                    !signedIn -> emptyFlow()
                    else -> {
                        extendPermissionViewModel.recheckPermissions()
                        combine(extendPermissionViewModel.permissionsChecked, extendPermissionViewModel.permissionsGranted) { checked, granted ->
                            if (granted) true else if (checked) false else null
                        }
                    }
                }
            }
                .collect { installed ->
                    val was = _uiState.value.installed
                    _uiState.update { it.copy(installed = installed) }
                    if (installed == true && was != true) {
                        setUp.withdraw()
                        _uiState.update { it.copy(setupInitiated = false) }
                        loadCurrentFolder()
                        // Only a grant that just arrived: on opening, start() has read it all already.
                        if (was == false) sharing.retry()
                        launch { editor.purgeOnce() }
                    }
                }
        }

        viewModelScope.launch {
            // A batch of small files lands faster than a folder lists.
            uploadQueue.changedFolders
                .filter { it == _uiState.value.path.last().nodeId }
                .debounce(FOLDER_REFRESH_DEBOUNCE)
                .collect { loadCurrentFolder() }
        }

        viewModelScope.launch {
            editor.changed.collect { loadCurrentFolder() }
        }

        viewModelScope.launch {
            // A folder made from the picker, or a file landing in the one shown: relisted in place, so a confirm isn't lost.
            uploadQueue.changedFolders
                .filter { it == _uiState.value.movePicker?.path?.last()?.nodeId }
                .debounce(FOLDER_REFRESH_DEBOUNCE)
                .collect { _uiState.value.movePicker?.let { showMoveFolder(it, relist = true) } }
        }

        viewModelScope.launch {
            // A batch lands file by file: told, and read again, once it's quiet.
            val outcomes = peerSends.outcomes.produceIn(this)
            while (true) {
                val batch = mutableListOf(outcomes.receive())
                while (true) batch += withTimeoutOrNull(PEER_RESULTS_QUIET) { outcomes.receive() } ?: break
                batch.groupBy { it.send.owner to it.message }.values.forEach { _events.send(FilesyncUiEvent.PeerSent(it)) }
                batch.filterIsInstance<FilesyncPeerOutcome.Delivered>().groupBy { it.send.owner }.forEach { (owner, landed) ->
                    sharing.refreshLanded(owner, landed.map { it.send.globalTransitId })
                }
            }
        }

        viewModelScope.launch {
            privateDriveOptIn.state(FilesyncPrivateDrive).collect { privateDrive ->
                val old = _uiState.getAndUpdate { it.copy(privateDrive = privateDrive) }
                // The server hid the drive's files from this device until it held the key.
                if (old.privateDrive.needsSignIn && !privateDrive.needsSignIn && old.installed == true) loadCurrentFolder()
            }
        }

        viewModelScope.launch {
            extendPermissionViewModel.checkFailed.filter { !setUp.needsSetUp.value }.collect { failed -> _uiState.update { it.copy(checkFailed = failed) } }
        }

        viewModelScope.launch { extendPermissionViewModel.cancelled.collect { setUp.withdraw() } }

        viewModelScope.launch {
            // Cancelled in the owner console while away: coming back must not ask again.
            extendPermissionViewModel.navigateAwayRequest.collect { setupPaused = false }
        }

        viewModelScope.launch {
            extendPermissionViewModel.uiState
                .filter { it is ExtendPermissionUiState.Dismissed }
                .collect { _uiState.update { s -> s.copy(setupInitiated = false) } }
        }
    }

    /** The page for the screen to open inside this press, if any. */
    fun turnOnSharing(): FilesyncSharingPage? = sharing.turnOn()

    fun onAction(action: FilesyncUiAction) {
        when (action) {
            // Drive's Set up first when it has no sign-in, whose sign-in presses again.
            FilesyncUiAction.SetupClicked -> setUp.press {
                _uiState.update { it.copy(setupInitiated = true) }
                extendPermissionViewModel.recheckPermissions()
            }

            FilesyncUiAction.Dismissed -> setUp.withdraw()

            // Leaving Chat makes setup's verdict stale (installing an installed app re-registers it): recheck on return.
            FilesyncUiAction.Paused -> if (_uiState.value.setupInitiated) {
                setupPaused = true
                extendPermissionViewModel.dismissDialog()
            }

            FilesyncUiAction.Resumed -> {
                sharing.resumed()
                if (setupPaused) {
                    setupPaused = false
                    onAction(FilesyncUiAction.SetupClicked)
                }
            }

            FilesyncUiAction.SetupLeft -> setupPaused = false

            FilesyncUiAction.RetryCheck -> extendPermissionViewModel.recheckPermissions()

            FilesyncUiAction.Refresh -> {
                missingKey.reset()
                loadCurrentFolder()
                sharing.loadRecipients()
            }

            FilesyncUiAction.NavigateUp -> {
                val path = _uiState.value.path
                if (path.size > 1) openPath(path.dropLast(1))
            }

            is FilesyncUiAction.NavigateToCrumb -> openPath(_uiState.value.path.take(action.index + 1))

            is FilesyncUiAction.OpenFolder -> openPath(action.path)

            is FilesyncUiAction.NodeClicked -> open(action.node)

            is FilesyncUiAction.SortBy -> arrange { it.copy(sort = it.sort.by(action.key)) }

            is FilesyncUiAction.FilterTag -> arrange { it.copy(tagFilter = action.name.takeIf { name -> name != it.tagFilter }) }

            is FilesyncUiAction.Select -> _uiState.update { it.copy(selection = it.selection.select(action.nodeId, action.mode, it.visibleIds)) }

            FilesyncUiAction.SelectAll -> _uiState.update { it.copy(selection = it.selection.all(it.visibleIds)) }

            FilesyncUiAction.ClearSelection -> _uiState.update { it.copy(selection = FilesyncSelection()) }

            is FilesyncUiAction.MoveSelection -> _uiState.update { it.copy(selection = it.selection.move(action.by, action.extend, it.visibleIds)) }

            is FilesyncUiAction.SendTo -> transfers.send(listOf(action.node), action.node.name, action.target)

            is FilesyncUiAction.AskShare -> if (action.nodes.isNotEmpty()) _uiState.update { it.copy(shareChooser = FilesyncShareChoice(action.nodes, FilesyncShareTarget.offered(action.nodes, opening = action.opening))) }

            FilesyncUiAction.DismissShare -> _uiState.update { it.copy(shareChooser = null) }

            is FilesyncUiAction.ShareTo -> {
                val nodes = _uiState.getAndUpdate { it.copy(shareChooser = null) }.shareChooser?.nodes ?: return
                if (action.target == FilesyncShareTarget.Person) sharing.ask(nodes) else transfers.send(nodes, zipName(nodes), action.target)
            }

            FilesyncUiAction.CancelTransfer -> transfers.cancel()

            is FilesyncUiAction.Bulk -> when (action.bulk) {
                FilesyncBulkAction.Download -> _uiState.value.liveSelected.takeIf { it.isNotEmpty() }?.let { transfers.send(it, zipName(it), FilesyncShareTarget.Download) }
                FilesyncBulkAction.Share -> onAction(FilesyncUiAction.AskShare(_uiState.value.liveSelected))
                FilesyncBulkAction.Move -> onAction(FilesyncUiAction.AskMove(_uiState.value.liveSelected.filter { it.movable }))
                FilesyncBulkAction.Delete -> onAction(FilesyncUiAction.AskDelete(_uiState.value.liveSelected))
                FilesyncBulkAction.Restore -> onAction(FilesyncUiAction.Restore(_uiState.value.selectedRemovedIds))
            }

            is FilesyncUiAction.PreviewGone -> repository.discard(action.path)

            is FilesyncUiAction.ShowDiscussion -> showDiscussion(action.nodeId)

            is FilesyncUiAction.ToggleReaction -> toggleReaction(action.emoji)

            FilesyncUiAction.SendComment -> sendComment()

            is FilesyncUiAction.FilesPicked -> uploadQueue.add(_uiState.value.path.last().nodeId, action.files)

            is FilesyncUiAction.RetryUpload -> uploadQueue.retry(action.id)

            is FilesyncUiAction.DismissUpload -> uploadQueue.dismiss(action.id)

            is FilesyncUiAction.CreateFolder -> if (!_uiState.value.inDesktops) uploadQueue.createFolder(_uiState.value.path.last().nodeId, action.name)

            FilesyncUiAction.ToggleShowDeleted -> {
                val show = !_uiState.value.showDeleted
                // A removed folder can only be browsed while deleted files show.
                val path = if (show) _uiState.value.path else _uiState.value.path.takeWhile { it.removedMs == null }
                arrange { it.copy(showDeleted = show, path = path).withNodes(if (path == it.path) it.nodes else emptyList()) }
                loadCurrentFolder()
            }

            is FilesyncUiAction.Restore -> {
                val ids = action.nodeIds - _uiState.value.restoring
                if (ids.isNotEmpty()) viewModelScope.launchBusy({ on -> _uiState.update { it.copy(restoring = if (on) it.restoring + ids else it.restoring - ids) } }) {
                    reportWrite(FilesyncUiEvent.Notice(FilesyncNotice.Restored), FilesyncError.RestoreFailed, _events::send) { editor.restore(ids) }
                }
            }

            is FilesyncUiAction.AskDelete -> {
                val state = _uiState.value
                if (action.nodes.isEmpty() || state.inDeletedFolder || state.checkingDelete) return
                if (action.nodes.none { it.isFolder }) return _uiState.update { it.copy(confirmDelete = action.nodes) }
                val folder = state.path.last().nodeId
                _uiState.update { it.copy(checkingDelete = true) }
                viewModelScope.launch {
                    val kept = try {
                        keptSpecialFolders(
                            action.nodes,
                            find = { repository.findNodes(it, FilesyncStatus.Live).nodes.values },
                            holding = { repository.holding(it, emptySet(), liveOnly = true) },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.e(e, TAG) { "checking special folders before a delete failed" }
                        _events.send(FilesyncError.DeleteCheckFailed.dueTo(e))
                        null
                    } finally {
                        _uiState.update { it.copy(checkingDelete = false) }
                    }
                    // The browser moved on meanwhile: what was asked about isn't on screen any more.
                    if (kept == null || _uiState.value.path.last().nodeId != folder) return@launch
                    _uiState.update { if (kept.folders.isEmpty()) it.copy(confirmDelete = action.nodes) else it.copy(keptFolders = kept) }
                }
            }

            FilesyncUiAction.DismissKeptFolders -> _uiState.update { it.copy(keptFolders = null, confirmDelete = it.keptFolders?.rest?.ifEmpty { null } ?: it.confirmDelete) }

            FilesyncUiAction.DismissDelete -> _uiState.update { it.copy(confirmDelete = null) }

            FilesyncUiAction.ConfirmDelete -> {
                val nodes = _uiState.getAndUpdate { it.copy(confirmDelete = null) }.confirmDelete ?: return
                val handles = transfers.handles
                viewModelScope.launch {
                    val removed = FilesyncUiEvent.Removed(nodes.mapTo(mutableSetOf()) { it.nodeId })
                    reportWrite(removed, FilesyncError.DeleteFailed, _events::send) {
                        editor.remove(nodes, handles).also { result ->
                            // Joins a kept dialog that is open, whose rest is still to be asked about.
                            if (result.kept.isNotEmpty()) _uiState.update {
                                it.copy(keptFolders = FilesyncKept((it.keptFolders?.folders.orEmpty() + result.kept).distinct(), it.keptFolders?.rest.orEmpty()))
                            }
                        }
                    }
                }
            }

            is FilesyncUiAction.AskMove -> if (action.nodes.isNotEmpty()) {
                // Starts where the browser is, unless that is a deleted folder or in one computers leave out, where nothing may go.
                val path = _uiState.value.path.takeWhile { it.removedMs == null && !it.notOnComputers }
                showMoveFolder(FilesyncMovePicker(action.nodes, path))
            }

            is FilesyncUiAction.MovePickerOpen -> _uiState.value.movePicker?.let { picker ->
                if (!picker.isMoving(action.folder.nodeId)) showMoveFolder(picker.copy(path = picker.path + FilesyncCrumb(action.folder.nodeId, action.folder.name)))
            }

            is FilesyncUiAction.MovePickerToCrumb -> _uiState.value.movePicker?.let { picker ->
                showMoveFolder(picker.copy(path = picker.path.take(action.index + 1)))
            }

            FilesyncUiAction.DismissMove -> {
                releaseIncomingShare()
                closeMovePicker()
            }

            is FilesyncUiAction.CreateFolderInPicker -> _uiState.value.movePicker?.takeUnless { it.inDesktops }?.let { picker ->
                uploadQueue.createFolder(picker.path.last().nodeId, action.name)
            }

            FilesyncUiAction.ConfirmMove -> {
                val picker = _uiState.value.movePicker?.takeIf { it.canMoveHere } ?: return
                closeMovePicker()
                if (picker.incoming.isNotEmpty()) {
                    val share = incomingShare.also { incomingShare = null }
                    // add() has copied every file into the upload sandbox when it completes.
                    uploadQueue.add(picker.path.last().nodeId, picker.incoming)
                        .invokeOnCompletion { share?.let(shareContentProcessor::cleanup) }
                    return
                }
                val handles = transfers.handles
                val target = picker.path.last()
                sharing.move(picker.nodes, target.nodeId) {
                    val moved = mutableListOf<Uuid>()
                    reportWrite(FilesyncUiEvent.Moved(target.name), FilesyncError.MoveFailed, _events::send) {
                        editor.move(picker.nodes, handles, picker.path.map { it.nodeId }, moved)
                    }
                    moved
                }
            }

            FilesyncUiAction.ConfirmLosingAccess -> sharing.confirmLosingAccess()
            FilesyncUiAction.DismissLosingAccess -> sharing.dismissLosingAccess()

            FilesyncUiAction.MakePrivate -> {
                val url = privateDriveOptIn.makePrivateUrl(FilesyncPrivateDrive, extendPermissionViewModel.callbackUrl())
                if (url != null) _events.trySend(FilesyncUiEvent.OpenOwnerConsole(url))
            }

            is FilesyncUiAction.SharingPageBlocked -> sharing.pageBlocked(action.page)

            is FilesyncUiAction.ShareWithConnection -> sharing.ask(action.nodes)

            is FilesyncUiAction.ShareWith -> sharing.share(action.audience, action.access, action.expiry, action.note)
            is FilesyncUiAction.ShareWithNewGroup -> sharing.shareWithNewGroup(action.name, action.members, action.access, action.expiry, action.note)
            is FilesyncUiAction.OpenFromChat -> action.sharer?.let(sharing::openFromChat) ?: sharing.openOwnShare(action.circleId)

            FilesyncUiAction.DismissShareWith -> sharing.dismiss()

            is FilesyncUiAction.ShowSharedWith -> sharing.showSharedWith(action.nodeId)

            is FilesyncUiAction.Unshare -> sharing.unshare(action.node, action.recipient)

            is FilesyncUiAction.OpenSharer -> sharing.openSharer(action.sharer)
            is FilesyncUiAction.SetSharerSync -> sharing.setSync(action.sharer, action.sync)
            FilesyncUiAction.CloseShareView -> sharing.closeShareView()

            is FilesyncUiAction.OpenSharedFolder -> sharing.openSharedFolder(action.path)

            is FilesyncUiAction.OpenRecipient -> sharing.openRecipient(action.recipient)
            is FilesyncUiAction.SetGroupMembers -> sharing.setGroupMembers(action.group, action.members)

            is FilesyncUiAction.StopSharing -> sharing.stopSharing(action.nodeId)
            FilesyncUiAction.StopSharingAll -> sharing.stopSharingAll()

            is FilesyncUiAction.ChangeExpiry -> sharing.changeExpiry(action.nodeId, action.expiry)

            is FilesyncUiAction.AddToShared -> sharing.addTarget()?.let { uploadQueue.add(it.folderId, action.files, it) }

            is FilesyncUiAction.ReplaceShared -> sharing.replaceTarget(action.node)?.let { uploadQueue.add(action.node.parentId, listOf(action.file), it) }

            is FilesyncUiAction.SaveShared -> {
                val owner = _uiState.value.sharing.sharer ?: return
                sharing.sharedHandle(action.node.nodeId)?.let { transfers.sendShared(action.node, it, owner, FilesyncShareTarget.Download) }
            }

            FilesyncUiAction.SignInAgain -> setUp.signInAgain()
        }
    }

    private fun zipName(nodes: List<FilesyncNode>) = FilesyncArchive.name(nodes, _uiState.value.path.last().name, ARCHIVE_FALLBACK_NAME)

    private var moveListJob: Job? = null

    private fun closeMovePicker() {
        moveListJob?.cancel()
        _uiState.update { it.copy(movePicker = null) }
    }

    private fun showMoveFolder(picker: FilesyncMovePicker, relist: Boolean = false) {
        if (!relist) _uiState.update { it.copy(movePicker = picker.copy(folders = emptyList(), loading = true, loadFailed = false)) }
        moveListJob?.cancel()
        moveListJob = viewModelScope.launch {
            val shown = try {
                val listed = repository.listFolder(picker.path.last().nodeId)
                val folders = listed.nodes.values.filter { it.takesMoves(listed.handles[it.nodeId]?.writable == true) }
                picker.copy(folders = folders.sortedBy { it.nameKey }, loading = false, loadFailed = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e, TAG) { "listing a folder to move into failed" }
                picker.copy(loading = false, loadFailed = true)
            }
            _uiState.update { state -> if (state.movePicker?.path == picker.path) state.copy(movePicker = shown) else state }
        }
    }

    private fun open(node: FilesyncNode) {
        when {
            node.isFolder -> openPath(_uiState.value.path + FilesyncCrumb(node.nodeId, node.name, node.removedMs))
            // A deleted file is restored, not opened; the screen asks first.
            node.removedMs == null -> onAction(FilesyncUiAction.AskShare(listOf(node), opening = true))
        }
    }

    private fun openPath(path: List<FilesyncCrumb>) {
        search.clearText()
        arrange { it.copy(path = path, query = "", tagFilter = null, selection = FilesyncSelection()).withNodes(emptyList()) }
        loadCurrentFolder()
    }

    private fun arrange(change: (FilesyncUiState) -> FilesyncUiState) = _uiState.update { change(it).arrange() }

    private fun showDiscussion(nodeId: Uuid) {
        val shown = _uiState.value.discussion
        if (shown?.nodeId == nodeId && !shown.failed) return
        if (shown?.nodeId != nodeId) commentDraft.clearText()
        discussionJob?.cancel()
        _uiState.update { it.copy(discussion = FilesyncDiscussion(nodeId)) }
        val handle = transfers.handles[nodeId]
        discussionJob = viewModelScope.launch {
            val loaded = try {
                discussions.load(nodeId, checkNotNull(handle) { "no handle for $nodeId" })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e, TAG) { "loading the reactions and comments of $nodeId failed" }
                FilesyncDiscussion(nodeId, loading = false, failed = true)
            }
            updateDiscussion(nodeId) { loaded }
        }
    }

    private fun toggleReaction(emoji: String) {
        val (shown, handle) = readyDiscussion() ?: return
        val adding = emoji !in shown.mine
        if (adding && !shown.canAddReaction) return
        updateDiscussion(shown.nodeId) { it.toggled(emoji) }
        viewModelScope.launch {
            try {
                reactionWrites.withLock { if (adding) discussions.react(handle, emoji) else discussions.unreact(handle, emoji) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e, TAG) { "${if (adding) "adding" else "removing"} a reaction on ${shown.nodeId} failed" }
                updateDiscussion(shown.nodeId) { it.toggled(emoji) }
                _events.send(FilesyncError.ReactionFailed.dueTo(e))
            }
        }
    }

    private fun sendComment() {
        val (shown, handle) = readyDiscussion()?.takeIf { !it.first.sending } ?: return
        val body = commentDraft.text.toString().trim().takeIf { it.isNotEmpty() } ?: return
        updateDiscussion(shown.nodeId) { it.copy(sending = true) }
        viewModelScope.launch {
            val added = try {
                discussions.comment(handle, body)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e, TAG) { "commenting on ${shown.nodeId} failed" }
                _events.send(FilesyncError.CommentFailed.dueTo(e))
                null
            }
            if (added != null && commentDraft.text.toString().trim() == body) commentDraft.clearText()
            updateDiscussion(shown.nodeId) { it.copy(sending = false, comments = it.comments + listOfNotNull(added)) }
        }
    }

    private fun readyDiscussion(): Pair<FilesyncDiscussion, FilesyncHandle>? {
        val shown = _uiState.value.discussion?.takeIf { it.ready } ?: return null
        return transfers.handles[shown.nodeId]?.let { shown to it }
    }

    private fun updateDiscussion(nodeId: Uuid, change: (FilesyncDiscussion) -> FilesyncDiscussion) =
        _uiState.update { s -> s.discussion?.takeIf { it.nodeId == nodeId }?.let { s.copy(discussion = change(it)) } ?: s }


    private fun loadCurrentFolder() {
        val path = _uiState.value.path
        val folderId = path.last().nodeId
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loadFailed = false, keyMissing = false) }
            try {
                val removed = path.filter { it.removedMs != null }.map { it.nodeId }
                val showDeleted = _uiState.value.showDeleted
                val (folder, now) = coroutineScope {
                    val folder = async { repository.listFolder(folderId, includeRemoved = showDeleted) }
                    // A restore from anywhere makes a removed crumb live again: ask the drive, not the trail.
                    val now = async { if (removed.isEmpty()) emptyMap() else repository.findNodes(removed, FilesyncStatus.Removed, FilesyncStatus.Live).nodes }
                    folder.await() to now.await()
                }
                // Recovered files stays hidden until a computer moves something into it; nothing removes it when empty.
                val recovered = FilesyncProtocol.RecoveredFilesNodeId
                val listed = if (folderId == FilesyncProtocol.RootNodeId && recovered in folder.nodes && !repository.holdsAny(recovered, showDeleted)) {
                    folder.nodes - recovered
                } else {
                    folder.nodes
                }
                transfers.handles = folder.handles
                // One deleted for good stays removed: nothing may be uploaded into it.
                val current = path.map { crumb ->
                    val node = now[crumb.nodeId]
                    if (crumb.removedMs == null || node == null) crumb else crumb.copy(removedMs = node.removedMs)
                }
                // In a removed folder, what is still live but written before its removal was deleted with it.
                val folderDeletedMs = current.last().removedMs
                val nodes = listed.values.filter { folderDeletedMs == null || it.removed || !FilesyncTrash.wentWith(it, folderDeletedMs) }
                arrange { state -> state.copy(isLoading = false, path = if (state.path == path) current else state.path).withNodes(nodes) }
                missingKey.reset()
                sharing.loadSharedIn(folderId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e, TAG) { "listing folder $folderId failed" }
                missingKey.read(e, knownLocked = _uiState.value.privateDrive.needsSignIn)
                // The key came, and the folder is being listed again.
                ensureActive()
                _uiState.update { it.copy(isLoading = false, loadFailed = true, keyMissing = e.isMissingDriveKey()) }
            }
        }
    }
}

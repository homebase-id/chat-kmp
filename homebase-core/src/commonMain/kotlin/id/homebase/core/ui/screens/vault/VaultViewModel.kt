@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.vault

import kotlinx.coroutines.flow.Flow
import id.homebase.core.ui.screens.privatedrive.SignInAgainAction
import id.homebase.core.config.VAULT_MINI_APP
import id.homebase.api.youauth.AppSession
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.privatedrive.PrivateDriveState
import id.homebase.core.privatedrive.VaultPrivateDrive
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.DriveSyncManager
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.services.LocalAttachmentContext
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.imageeditor.ui.CropResultBus
import id.homebase.imageeditor.ui.DrawResultBus
import id.homebase.core.pdf.PDF_CARD_RENDER_WIDTH
import id.homebase.core.pdf.generatePdfThumbnailFromFile
import id.homebase.core.config.vaultDefaultSections
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.sync.DriveRegistry
import id.homebase.core.config.webDropLabeledDrive
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import id.homebase.core.webdrop.WebDropProtocol
import id.homebase.core.ui.screens.vault.model.VaultEntry
import id.homebase.core.ui.screens.vault.model.webDropFileNames
import id.homebase.core.ui.screens.vault.model.webDropGuardKey
import id.homebase.core.ui.screens.vault.model.VaultSection
import id.homebase.core.ui.screens.vault.model.VaultSectionContent
import id.homebase.api.file.contentType
import id.homebase.api.file.contentTypeFromBytes
import id.homebase.core.vault.VaultPreferences
import id.homebase.core.scan.ScannedDocumentType
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.scan.classifyScan
import id.homebase.resources.MR
import id.homebase.resources.vault_scan_type_card
import id.homebase.resources.vault_scan_type_document
import id.homebase.resources.vault_scan_type_id_card
import id.homebase.resources.vault_scan_type_payment_card
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import id.homebase.api.client.KeyHeader
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.fileSuffixFromBytes
import id.homebase.api.sync.DriveState
import id.homebase.core.files.materializeForUpload
import id.homebase.core.files.toUploadPath
import io.github.vinceglb.filekit.name
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.readBytes
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val TAG = "VaultViewModel"
private const val SCAN_TEMP_PREFIX = "vault_scan_"
private const val EDIT_TEMP_PREFIX = "vault_edit_"

class VaultViewModel(
    private val vaultPreferences: VaultPreferences,
    private val vaultPermissionViewModel: ExtendPermissionViewModel,
    private val vaultStream: VaultStream,
    private val vaultService: VaultService,
    private val vaultUploaderService: VaultUploaderService,
    private val eventBus: EventBus,
    private val optionalDriveActivation: OptionalDriveActivation,
    private val driveRegistry: DriveRegistry,
    private val localAttachmentStore: LocalAttachmentContextStore,
    private val fileOperationsProvider: FileOperationsProvider,
    private val driveSyncManager: DriveSyncManager,
    private val cropResultBus: CropResultBus,
    private val drawResultBus: DrawResultBus,
    private val webDropShareFlowState: WebDropShareFlowState,
    private val vaultShareFlowState: VaultShareFlowState,
    private val shareContentProcessor: ShareContentProcessor,
    private val privateDriveOptIn: PrivateDriveOptIn,
    private val vaultSession: AppSession,
) : ViewModel() {

    val needsSetUp: StateFlow<Boolean> = vaultSession.needsSetUp
    // Its permissions are checked once a sign-in is there: also one a locked start read late.
    val signedIn: StateFlow<Boolean> = vaultSession.signIn.map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, vaultSession.signIn.value != null)

    private val _signInFailed = MutableStateFlow(false)
    val signInFailed: StateFlow<Boolean> = _signInFailed.asStateFlow()
    private val signIn = SignInAgainAction(privateDriveOptIn, viewModelScope) { failed ->
        _signInFailed.value = failed
        // While Vault needs Set up, its prompt and onboarding show the failure themselves.
        if (failed && !needsSetUp.value) _events.tryEmit(VaultUiEvent.Error(VaultError.SignInAgainFailed))
    }
    // Collected by the screen showing now, VaultScreen or onboarding; kept until one does.
    val openSignIn: Flow<String> = signIn.open
    // Activation follows a granted check only once the user asked for it.
    private var setupRequested = false
    // A second press while the first still reads the stored sign-in is the same press.
    private var setupStarting: Job? = null

    val pendingShare: StateFlow<VaultShareDraft?> = vaultShareFlowState.pending

    private val _overlayState = MutableStateFlow<VaultOverlay?>(null)
    private val _syncingState = MutableStateFlow(false)
    private val _checkingPermissions = MutableStateFlow(false)
    private val _preparingShareKeys = MutableStateFlow<Set<String>>(emptySet())
    private val _webDropActivated = MutableStateFlow(false)
    private val _pendingEditor = MutableStateFlow<VaultPendingEditor?>(null)

    override fun onCleared() {
        editorShare?.let { shareContentProcessor.cleanup(it.share) }
    }

    private class EditorShare(val share: SharedContentDescriptor, val documentsAdded: Job?)

    private var editorShare: EditorShare? = null

    // Paths the staged-image editor wrote; the only files this screen may delete from a staged list, which can hold a person's own picked file.
    private val editCopies = mutableSetOf<String>()

    /**
     * True while a crop/draw screen is navigated to on top of Vault. That forward-navigation
     * disposes VaultScreen, firing its `onDispose` -> [VaultUiAction.CloseOverlay]; this flag
     * tells the CloseOverlay handler to KEEP the gallery overlay in state across the round-trip
     * so the user lands back where they were (page refreshing in place) instead of on the grid.
     * It guards only the crop/draw round-trip: set right before the nav event, consumed by the
     * one dispose-driven CloseOverlay it is meant to swallow, and cleared again when the edit
     * result returns — so a genuine back-out of Vault still closes the overlay.
     */
    private var imageEditNavInFlight = false

    val uiState: StateFlow<VaultUiState> = combine(
        combine(vaultStream.sections, vaultStream.entriesBySection, vaultStream.isLoaded) { s, e, l ->
            Triple(s, e, l)
        },
        combine(_overlayState, _pendingEditor) { o, p -> o to p },
        combine(_syncingState, privateDriveOptIn.state(VaultPrivateDrive)) { s, p -> s to p },
        _checkingPermissions,
        combine(_preparingShareKeys, _webDropActivated) { p, w -> p to w },
    ) { (sections, entriesBySection, isLoaded), (overlay, pendingEditor), (syncing, privateDrive), checkingPermissions, (preparing, webDrop) ->
        buildUiState(sections, entriesBySection, isLoaded, overlay, pendingEditor, syncing, checkingPermissions, preparing, webDrop, privateDrive)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        // Seed the initial value from VaultStream's CURRENT cached snapshot. VaultStream is a
        // singleton that keeps its loaded sections across screen re-entry, but a freshly created
        // VaultViewModel's stateIn would otherwise emit the empty + loading default VaultUiState()
        // (isLoading = true, no sections) for the frame before the combine's first emission —
        // flashing the full-screen spinner (VaultContent shows it on
        // `(isLoading || isSyncing) && sections.isEmpty()`) on every Vault entry even though the
        // data is already cached. Seeding from cache renders the cached sections immediately and
        // spins only on a genuine cold load (stream not loaded yet → isLoaded = false, empty).
        buildUiState(
            sections = vaultStream.sections.value,
            entriesBySection = vaultStream.entriesBySection.value,
            isLoaded = vaultStream.isLoaded.value,
            overlay = _overlayState.value,
            pendingEditor = _pendingEditor.value,
            syncing = _syncingState.value,
            checkingPermissions = _checkingPermissions.value,
            preparingShareKeys = _preparingShareKeys.value,
            webDropActivated = _webDropActivated.value,
            privateDrive = privateDriveOptIn.currentState(VaultPrivateDrive),
        ),
    )

    /**
     * Builds the [VaultUiState] from the stream + overlay inputs. Shared by the [uiState] combine
     * and the cache-seeded `stateIn` initial value above so the two can never drift.
     */
    private fun buildUiState(
        sections: List<VaultSection>,
        entriesBySection: Map<Uuid, List<VaultEntry>>,
        isLoaded: Boolean,
        overlay: VaultOverlay?,
        pendingEditor: VaultPendingEditor?,
        syncing: Boolean,
        checkingPermissions: Boolean,
        preparingShareKeys: Set<String>,
        webDropActivated: Boolean,
        privateDrive: PrivateDriveState,
    ): VaultUiState {
        val sectionModels = sections.mapIndexed { index, section ->
            section.copy(
                entries = entriesBySection[section.sectionId] ?: emptyList(),
                isFirst = index == 0,
                isLast = index == sections.size - 1,
            )
        }
        val refreshedOverlay = (overlay as? VaultOverlay.Gallery)?.let { gallery ->
            val freshFile = sectionModels.flatMap { it.entries }.find { it.uniqueId == gallery.file.uniqueId }
            if (freshFile != null) gallery.copy(file = freshFile) else gallery
        }
        return VaultUiState(
            sections = sectionModels,
            isLoading = !isLoaded,
            isSyncing = syncing,
            isCheckingPermissions = checkingPermissions,
            fullScreenOverlay = refreshedOverlay ?: overlay,
            preparingShareKeys = preparingShareKeys,
            pendingEditor = pendingEditor,
            webDropActivated = webDropActivated,
            privateDrive = privateDrive,
        )
    }

    private val _events = MutableSharedFlow<VaultUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<VaultUiEvent> = _events.asSharedFlow()

    val vaultExtendPermissionViewModel: ExtendPermissionViewModel
        get() = vaultPermissionViewModel

    private val _isActivated = MutableStateFlow<Boolean?>(null)
    val isActivated: StateFlow<Boolean?> = _isActivated.asStateFlow()

    private suspend fun isVaultRegistered(): Boolean {
        val drives = driveRegistry.bootstrap()
        val found = drives.any { it.drive.alias == vaultLabeledDrive.drive.alias }
        Logger.i(tag = TAG) { "isVaultRegistered: $found (registry has ${drives.size} drive(s))" }
        return found
    }

    init {
        addCloseable(vaultPermissionViewModel)
        viewModelScope.launch {
            optionalDriveActivation.isActivatedFlow(webDropLabeledDrive).collect { activated ->
                _webDropActivated.value = activated
            }
        }

        // React to VaultStream reset/load cycles (logout → login as different user).
        // When isLoaded flips false (reset) → null out activation so the UI shows
        // loading. When it flips true (loadAll done) → re-check DriveRegistry.
        viewModelScope.launch {
            vaultStream.isLoaded.collect { loaded ->
                if (!loaded) {
                    _isActivated.value = null
                } else if (_isActivated.value == null) {
                    val hasDrive = isVaultRegistered()
                    _isActivated.value = hasDrive
                    Logger.i(tag = TAG) { "isLoaded→true: isActivated=$hasDrive" }
                    // Intentionally NO eager mount here. A registered vault is mounted by
                    // AuthConnectionCoordinator's login-time pre-mount loop (it's in the
                    // DriveRegistry) before the WebSocket connects, and observeDriveSyncStatus()
                    // confirms activation once the drive appears in driveStatuses. Mounting it
                    // again from here raced that pre-mount and triggered a redundant WS reconnect
                    // → second syncAll → the post-login "0 records" sync-screen regression.
                    // First-time activation still mounts via handleActivation().
                }
            }
        }

        // When user grants permissions via the extend-permission dialog (browser callback),
        // automatically proceed with vault activation — no need to tap Setup again.
        viewModelScope.launch {
            vaultPermissionViewModel.permissionsGranted
                .filter { it }
                .collect {
                    if (setupRequested && _isActivated.value != true) {
                        handleActivation()
                    }
                }
        }
        // Cancelling the permission dialog takes the request back; confirming it also dismisses it, and keeps it.
        viewModelScope.launch { vaultPermissionViewModel.cancelled.collect { setupRequested = false } }

        observeDriveSyncStatus()
        observeOutboxFailures()
    }

    private fun observeDriveSyncStatus() {
        viewModelScope.launch {
            driveSyncManager.driveStatuses
                .map { it[vaultLabeledDrive.drive.alias]?.state }
                .collect { state ->
                    if (state != null && _isActivated.value != true) {
                        _isActivated.update { true }
                        Logger.i(tag = TAG) { "observeDriveSyncStatus: vault drive appeared in driveStatuses — setting isActivated=true" }
                    }
                    _syncingState.update { state is DriveState.Synchronizing }
                }
        }
    }

    private suspend fun handleActivation() {
        setupRequested = false
        _checkingPermissions.update { false }
        val alreadyRegistered = isVaultRegistered()
        if (!alreadyRegistered) {
            Logger.i(tag = TAG) { "activation: first-time setup — mounting drive + creating sections" }
            optionalDriveActivation.activate(vaultLabeledDrive)
            createDefaultSections()
        } else {
            Logger.i(tag = TAG) { "activation: vault already registered — mounting drive" }
            optionalDriveActivation.activate(vaultLabeledDrive)
        }
        _isActivated.update { true }
        _events.tryEmit(VaultUiEvent.Activated)
    }

    private suspend fun createDefaultSections() {
        vaultStream.loadAll()
        val existingIds = vaultStream.sections.value.map { it.sectionId }.toSet()
        Logger.i(tag = TAG) { "createDefaultSections: ${existingIds.size} existing section(s) in local DB" }
        vaultDefaultSections.forEachIndexed { index, (id, title) ->
            if (id !in existingIds) {
                Logger.i(tag = TAG) { "createDefaultSections: creating '$title' ($id)" }
                vaultService.createSection(id, VaultSectionContent(title, index))
            } else {
                Logger.d(tag = TAG) { "createDefaultSections: '$title' ($id) already exists — skipping" }
            }
        }
    }

    private fun makePrivate() {
        privateDriveOptIn.makePrivateUrl(VaultPrivateDrive, vaultPermissionViewModel.callbackUrl())
            ?.let { _events.tryEmit(VaultUiEvent.OpenOwnerConsole(it)) }
    }

    fun onAction(action: VaultUiAction) {
        when (action) {
            is VaultUiAction.EntryClicked,
            is VaultUiAction.AddSection,
            is VaultUiAction.RenameSection,
            is VaultUiAction.DeleteSection,
            is VaultUiAction.MoveSectionUp,
            is VaultUiAction.MoveSectionDown,
            is VaultUiAction.AddEntryToSection,
            is VaultUiAction.AddSharedFiles,
            is VaultUiAction.AppendPages,
            is VaultUiAction.ConfirmAddEditor,
            is VaultUiAction.EditStagedImage,
            is VaultUiAction.EditExistingPage,
            is VaultUiAction.DeletePage,
            is VaultUiAction.UpdateNotes,
            is VaultUiAction.UpdateLabel,
            is VaultUiAction.MoveEntryToSection,
            is VaultUiAction.SharePage,
            is VaultUiAction.SendAsWebDrop,
            is VaultUiAction.SavePage,
            is VaultUiAction.ShareFile,
            is VaultUiAction.RenameFile,
            is VaultUiAction.DeleteFile,
            is VaultUiAction.CloseOverlay -> vaultPreferences.recordUserAction()
            else -> {}
        }

        when (action) {
            VaultUiAction.SignInAgain -> if (needsSetUp.value) signIn.setUp(VAULT_MINI_APP, vaultSession) else signIn.start()
            VaultUiAction.MakePrivate -> makePrivate()

            VaultUiAction.SetupClicked -> if (setupStarting?.isActive != true) setupStarting = viewModelScope.launch {
                // Also a stored sign-in a locked start couldn't read yet.
                if (!vaultSession.ready()) {
                    // Vault's own Set up first; its sign-in carries this setup on.
                    signIn.setUp(VAULT_MINI_APP, vaultSession) { onAction(VaultUiAction.SetupClicked) }
                    return@launch
                }
                setupRequested = true
                _checkingPermissions.update { true }
                if (vaultPermissionViewModel.permissionsGranted.value) {
                    handleActivation()
                } else {
                    vaultPermissionViewModel.recheckPermissions()
                }
            }

            VaultUiAction.DismissOnboardingClicked -> {
                signIn.cancelSetUp()
                setupRequested = false
                viewModelScope.launch {
                    vaultPreferences.setIconVisible(false)
                    _events.tryEmit(VaultUiEvent.CloseOnboarding)
                }
            }

            is VaultUiAction.AddSection -> handleAddSection(action.title)
            is VaultUiAction.RenameSection -> handleRenameSection(action.section, action.newTitle)
            is VaultUiAction.DeleteSection -> handleDeleteSection(action.section)
            is VaultUiAction.MoveSectionUp -> handleMoveSectionUp(action.section)
            is VaultUiAction.MoveSectionDown -> handleMoveSectionDown(action.section)
            is VaultUiAction.AddEntryToSection -> handleAddEntryToSection(action)
            is VaultUiAction.AddScannedPages -> handleAddScannedPages(action)
            is VaultUiAction.AppendPages -> handleAppendPages(action)
            is VaultUiAction.OpenAddEditor -> handleOpenAddEditor(action)
            is VaultUiAction.AddSharedFiles -> handleAddSharedFiles(action)
            VaultUiAction.DismissShare -> vaultShareFlowState.clear()
            is VaultUiAction.AddToEditor -> handleAddToEditor(action)
            is VaultUiAction.RemoveFromEditor -> handleRemoveFromEditor(action)
            is VaultUiAction.SetEditorName -> _pendingEditor.update { it?.copy(name = action.name) }
            is VaultUiAction.SetEditorPage -> _pendingEditor.update { it?.copy(currentPage = action.page) }
            is VaultUiAction.EditStagedImage -> handleEditStagedImage(action)
            is VaultUiAction.ConfirmAddEditor -> handleConfirmAddEditor(action)
            VaultUiAction.DismissAddEditor -> {
                imageEditNavInFlight = false
                releaseEditorShare()
                val editor = _pendingEditor.value
                editor?.let { deleteEditCopies(it.stagedFiles()) }
                _pendingEditor.update { null }
                if (editor?.isScan == true) editor.stagedFiles().forEach(::deleteScanTemp)
            }
            is VaultUiAction.EditExistingPage -> handleEditExistingPage(action)
            is VaultUiAction.DeletePage -> handleDeletePage(action)
            is VaultUiAction.UpdateNotes -> handleUpdateNotes(action)
            is VaultUiAction.UpdateLabel -> handleUpdateLabel(action)
            is VaultUiAction.MoveEntryToSection -> handleMoveEntryToSection(action)
            is VaultUiAction.SharePage -> handleSharePage(action)
            is VaultUiAction.SendAsWebDrop -> handleSendAsWebDrop(action)
            is VaultUiAction.SavePage -> handleSavePage(action)
            is VaultUiAction.EntryClicked -> handleEntryClicked(action)
            is VaultUiAction.ShareFile -> handleShareFile(action)
            is VaultUiAction.RenameFile -> handleRenameFile(action)
            is VaultUiAction.DeleteFile -> handleDeleteFile(action)
            VaultUiAction.CloseOverlay -> {
                // While a crop/draw nav is in flight, the forward-navigation has disposed
                // VaultScreen, firing its onDispose -> CloseOverlay. That is NOT a real close,
                // so keep the gallery overlay in state across the round-trip. Consume the flag
                // (one-shot) so this only swallows that single dispose-driven close — a genuine
                // back-out of Vault afterwards still closes the overlay.
                if (imageEditNavInFlight) {
                    imageEditNavInFlight = false
                } else {
                    _overlayState.update { null }
                }
            }
            VaultUiAction.RefreshFiles -> { /* handled by VaultStream event observation */
            }
        }
    }

    // region Section handlers

    private fun handleAddSection(title: String) {
        viewModelScope.launch {
            val sections = vaultStream.sections.value
            val maxOrder = sections.maxOfOrNull { it.sortOrder } ?: -1
            val sectionId = Uuid.random()
            val keyHeader = KeyHeader.newRandom16()
            val success = vaultService.createSection(
                sectionId,
                VaultSectionContent(title, maxOrder + 1),
                keyHeader,
            )
            if (success) {
                vaultStream.insertOptimisticSection(VaultSection(
                    sectionId = sectionId,
                    fileId = sectionId,
                    title = title,
                    sortOrder = maxOrder + 1,
                    entries = emptyList(),
                    keyHeader = keyHeader,
                ))
            } else {
                _events.tryEmit(VaultUiEvent.Error(VaultError.CreateSectionFailed))
            }
        }
    }

    private fun handleRenameSection(section: VaultSection, newTitle: String) {
        viewModelScope.launch {
            val keyHeader = section.keyHeader ?: return@launch
            val success = vaultService.updateSection(
                sectionUniqueId = section.sectionId,
                sectionContent = VaultSectionContent(newTitle, section.sortOrder),
                versionTag = section.versionTag,
                keyHeader = keyHeader,
            )
            if (success) {
                vaultStream.updateOptimisticSection(section.copy(title = newTitle))
            } else {
                _events.tryEmit(VaultUiEvent.Error(VaultError.RenameSectionFailed))
            }
        }
    }

    private fun handleDeleteSection(section: VaultSection) {
        vaultStream.removeSection(section.sectionId)
        viewModelScope.launch {
            val success = vaultService.deleteSection(section.sectionId, section.fileId)
            if (!success) _events.tryEmit(VaultUiEvent.Error(VaultError.DeleteSectionFailed))
        }
    }

    private fun handleMoveSectionUp(section: VaultSection) {
        val sections = vaultStream.sections.value
        val idx = sections.indexOfFirst { it.sectionId == section.sectionId }
        if (idx <= 0) return
        swapSectionOrder(sections[idx], sections[idx - 1])
    }

    private fun handleMoveSectionDown(section: VaultSection) {
        val sections = vaultStream.sections.value
        val idx = sections.indexOfFirst { it.sectionId == section.sectionId }
        if (idx < 0 || idx >= sections.size - 1) return
        swapSectionOrder(sections[idx], sections[idx + 1])
    }

    private fun swapSectionOrder(a: VaultSection, b: VaultSection) {
        val aKey = a.keyHeader ?: return
        val bKey = b.keyHeader ?: return

        vaultStream.updateOptimisticSection(a.copy(sortOrder = b.sortOrder))
        vaultStream.updateOptimisticSection(b.copy(sortOrder = a.sortOrder))
        vaultStream.resortSections()

        viewModelScope.launch {
            val aSuccess = vaultService.updateSection(
                a.sectionId,
                VaultSectionContent(a.title, b.sortOrder),
                a.versionTag,
                aKey,
            )
            val bSuccess = vaultService.updateSection(
                b.sectionId,
                VaultSectionContent(b.title, a.sortOrder),
                b.versionTag,
                bKey,
            )
            if (!aSuccess || !bSuccess) {
                vaultStream.updateOptimisticSection(a)
                vaultStream.updateOptimisticSection(b)
                vaultStream.resortSections()
            }
        }
    }

    // endregion

    // region Entry handlers

    private fun handleAddEntryToSection(action: VaultUiAction.AddEntryToSection): Job? {
        val files = action.files
        if (files.isEmpty()) return null

        val firstName = files.first().name
        // The user-typed value is the entry's editable label, NOT its file name.
        val label = action.entryName?.ifBlank { null }
        val firstContentType = files.first().contentType()
        val pendingId = Uuid.random()

        val fileContentTypes = files.map { file ->
            file.contentType()
        }

        val placeholderDescriptors = fileContentTypes.mapIndexed { index, contentType ->
            PayloadDescriptor(
                key = VaultEntry.pageKey(index),
                contentType = contentType,
            )
        }

        val pendingItem = VaultEntry(
            fileId = pendingId,
            uniqueId = pendingId,
            driveId = Uuid.NIL,
            fileName = firstName,
            label = label,
            contentType = firstContentType,
            sizeBytes = 0L,
            createdAt = kotlin.time.Clock.System.now().toEpochMilliseconds(),
            previewThumbnail = null,
            keyHeader = KeyHeader.empty(),
            isEncrypted = false,
            versionTag = null,
            uploadStatus = VaultUploadStatus.Preparing,
            isPending = true,
            groupId = action.sectionId,
            payloadDescriptors = placeholderDescriptors,
        )

        files.forEachIndexed { index, file ->
            if (fileContentTypes[index] != "application/pdf") previewPicked(pendingId, placeholderDescriptors[index].key, file)
        }
        vaultStream.insertOptimisticEntry(pendingItem, action.sectionId)

        return viewModelScope.launch {
            var fileData: List<Pair<String, String>> = emptyList()
            try {
                fileData = files.mapIndexed { index, file -> file.uploadCopy() to fileContentTypes[index] }

                if (firstContentType == "application/pdf") {
                    try {
                        val pdfResult = withContext(Dispatchers.Default) {
                            generatePdfThumbnailFromFile(fileData.first().first, PDF_CARD_RENDER_WIDTH)
                        }
                        val thumbBytes = pdfResult?.thumbnailBytes
                        if (thumbBytes != null) {
                            val thumbPath = fileOperationsProvider.writeBytesToTempFile(
                                thumbBytes, "pdf_card_", ".jpg",
                            )
                            localAttachmentStore.put(
                                pendingId,
                                VaultEntry.DEFAULT_PAYLOAD_KEY,
                                LocalAttachmentContext.Image(localFilePath = thumbPath, aspectRatio = null),
                            )
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w(e, TAG) { "PDF card thumbnail generation failed" }
                    }
                }

                val uniqueId = vaultUploaderService.uploadFile(
                    entryName = firstName,
                    label = label,
                    files = fileData,
                    scope = viewModelScope,
                    groupId = action.sectionId,
                    uniqueId = pendingId,
                )
                if (uniqueId == null) {
                    vaultStream.updateOptimisticEntry(
                        pendingItem.copy(uploadStatus = VaultUploadStatus.Failed("Upload failed"))
                    )
                    _events.tryEmit(VaultUiEvent.Error(VaultError.UploadFailed(firstName)))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                deleteCopies(fileData, files)
                throw e
            } catch (e: Exception) {
                deleteCopies(fileData, files)
                vaultStream.updateOptimisticEntry(
                    pendingItem.copy(uploadStatus = VaultUploadStatus.Failed("Upload failed"))
                )
                _events.tryEmit(VaultUiEvent.Error(VaultError.UploadFailed(firstName)))
            } finally {
                if (action.deleteSources) deleteSources(fileData, files)
                deleteEditCopies(files)
            }
        }
    }

    private fun handleEntryClicked(action: VaultUiAction.EntryClicked) {
        val file = action.file
        val isUploading = file.uploadStatus is VaultUploadStatus.Preparing ||
            file.uploadStatus is VaultUploadStatus.Uploading
        if (file.isPending || isUploading) return

        if (file.isNote) {
            val sectionId = file.groupId ?: return
            _events.tryEmit(VaultUiEvent.OpenNoteEditor(sectionId, file.uniqueId))
        } else {
            _overlayState.update { VaultOverlay.Gallery(file) }
        }
    }

    private fun handleShareFile(action: VaultUiAction.ShareFile) {
        val file = action.file
        if (file.isPending) return
        viewModelScope.launch {
            val firstKey = file.payloadDescriptors.firstOrNull()?.key ?: return@launch
            val download = vaultUploaderService.downloadPayload(file, firstKey)
            if (download != null) {
                _events.tryEmit(
                    VaultUiEvent.ShareFileReady(download.path, download.name, download.contentType),
                )
            } else {
                _events.tryEmit(VaultUiEvent.Error(VaultError.DownloadFailed))
            }
        }
    }

    private fun handleRenameFile(action: VaultUiAction.RenameFile) {
        val file = action.file
        vaultStream.updateOptimisticEntry(file.copy(fileName = action.newName))
        viewModelScope.launch {
            val success = vaultService.renameEntry(
                uniqueId = file.uniqueId,
                newName = action.newName,
                existingLabel = file.label,
                existingNotes = file.notes,
                groupId = file.groupId,
                versionTag = file.versionTag,
                keyHeader = file.keyHeader,
            )
            if (!success) _events.tryEmit(VaultUiEvent.Error(VaultError.RenameFileFailed(file.fileName)))
        }
    }

    private fun handleDeleteFile(action: VaultUiAction.DeleteFile) {
        _overlayState.update { null }
        vaultStream.removeEntry(action.file.uniqueId)
        viewModelScope.launch {
            val success = vaultService.deleteEntry(action.file.uniqueId, action.file.fileId)
            if (!success) _events.tryEmit(VaultUiEvent.Error(VaultError.DeleteFileFailed(action.file.fileName)))
        }
    }

    private fun handleAddScannedPages(action: VaultUiAction.AddScannedPages) {
        if (action.appendTo == null && action.sectionId == null) return
        viewModelScope.launch {
            try {
                val files = action.pages.map { platformFileFromPath(fileOperationsProvider.writeBytesToTempFile(it, SCAN_TEMP_PREFIX, ".jpg")) }
                onAction(VaultUiAction.OpenAddEditor(files, action.sectionId, action.appendTo, isScan = true))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "Staging scanned pages failed" }
                _events.tryEmit(VaultUiEvent.Error(VaultError.UploadFailed(getString(MR.string.vault_scan_type_document))))
            }
        }
    }

    private fun ScannedDocumentType.labelRes(): StringResource = when (this) {
        ScannedDocumentType.PaymentCard -> MR.string.vault_scan_type_payment_card
        ScannedDocumentType.IdCard -> MR.string.vault_scan_type_id_card
        ScannedDocumentType.Card -> MR.string.vault_scan_type_card
        ScannedDocumentType.Document -> MR.string.vault_scan_type_document
    }

    private fun handleAppendPages(action: VaultUiAction.AppendPages) {
        val contentTypes = action.newFiles.map { it.contentType() }

        val start = action.file.nextPageIndex()
        val placeholders = contentTypes.mapIndexed { i, contentType ->
            PayloadDescriptor(key = VaultEntry.pageKey(start + i), contentType = contentType)
        }

        action.newFiles.forEachIndexed { i, file -> previewPicked(action.file.uniqueId, placeholders[i].key, file) }

        val optimisticEntry = action.file.copy(
            payloadDescriptors = action.file.payloadDescriptors + placeholders,
        )
        vaultStream.updateOptimisticEntry(optimisticEntry)

        viewModelScope.launch {
            var uploadData: List<Pair<String, String>> = emptyList()
            try {
                uploadData = action.newFiles.mapIndexed { index, file -> file.uploadCopy() to contentTypes[index] }
                val success = vaultUploaderService.appendPages(
                    file = action.file,
                    newFiles = uploadData,
                    scope = viewModelScope,
                )
                if (!success) {
                    deleteCopies(uploadData, action.newFiles)
                    vaultStream.updateOptimisticEntry(action.file)
                    _events.tryEmit(VaultUiEvent.Error(VaultError.AppendPagesFailed))
                }
            } finally {
                if (action.deleteSources) deleteSources(uploadData, action.newFiles)
                deleteEditCopies(action.newFiles)
            }
        }
    }

    // The picker's grant doesn't last and the browser has no paths; the upload reads a copy the app owns.
    private suspend fun PlatformFile.uploadCopy(): String =
        materializeForUpload(fileOperationsProvider).toUploadPath(fileOperationsProvider)

    // On native toString() is the picked path, readable while the picker's grant is live; on web nothing previews.
    private fun previewPicked(entryId: Uuid, payloadKey: String, file: PlatformFile) =
        localAttachmentStore.put(entryId, payloadKey, LocalAttachmentContext.Image(localFilePath = file.toString(), aspectRatio = null))

    // Plaintext scan copies must not outlive the save: the upload has encrypted the bytes by the time it returns.
    private fun deleteSources(uploads: List<Pair<String, String>>, picked: List<PlatformFile>) {
        (uploads.map { it.first } + picked.map { it.toString() }).distinct()
            .forEach(::deleteOwnTemp)
    }

    // A file already in the app's cache is uploaded as it is, not copied: it isn't ours to delete here.
    private fun deleteCopies(uploads: List<Pair<String, String>>, picked: List<PlatformFile>) {
        uploads.forEachIndexed { i, (path, _) ->
            if (path != picked[i].toString()) runCatching { fileOperationsProvider.deleteTempFile(path) }
        }
    }

    private fun deleteEditCopies(files: List<PlatformFile>) {
        files.forEach { file ->
            val path = file.toString()
            if (editCopies.remove(path)) runCatching { fileOperationsProvider.deleteTempFile(path) }
        }
    }

    private fun stagedFile(att: AttachmentPendingFile): PlatformFile? = when (att) {
        is AttachmentPendingFile.FileImage -> att.file
        is AttachmentPendingFile.File -> att.file
        else -> null
    }

    // region Add-pictures editor (reuses image-editor-ui's crop/draw seam)

    private fun stageAttachment(file: PlatformFile): AttachmentPendingFile {
        val ct = file.contentType()
        return if (ct.startsWith("image/")) {
            AttachmentPendingFile.FileImage(id = Uuid.random(), file = file, sourceContentType = ct)
        } else {
            AttachmentPendingFile.File(id = Uuid.random(), file = file)
        }
    }

    private fun handleOpenAddEditor(action: VaultUiAction.OpenAddEditor) {
        if (action.files.isEmpty()) return
        _pendingEditor.update {
            VaultPendingEditor(
                attachments = action.files.map { stageAttachment(it) },
                sectionId = action.sectionId,
                appendTo = action.appendTo,
                isScan = action.isScan,
            )
        }
    }

    private fun handleAddSharedFiles(action: VaultUiAction.AddSharedFiles) {
        val draft = vaultShareFlowState.consume() ?: return
        val documentsAdded = handleAddEntryToSection(VaultUiAction.AddEntryToSection(action.sectionId, draft.documents))
        if (draft.images.isEmpty()) return cleanupAfter(draft.share, documentsAdded)
        releaseEditorShare()
        editorShare = EditorShare(draft.share, documentsAdded)
        handleOpenAddEditor(VaultUiAction.OpenAddEditor(draft.images, action.sectionId, appendTo = null))
    }

    // An add may upload straight from the share's files, so they go only once every add has ended; ATOMIC so logout still cleans up.
    private fun cleanupAfter(share: SharedContentDescriptor, vararg adds: Job?) {
        viewModelScope.launch(start = CoroutineStart.ATOMIC) {
            try {
                adds.forEach { it?.join() }
            } finally {
                shareContentProcessor.cleanup(share)
            }
        }
    }

    private fun releaseEditorShare(editorAdd: Job? = null) {
        editorShare?.let { cleanupAfter(it.share, it.documentsAdded, editorAdd) }
        editorShare = null
    }

    private fun handleAddToEditor(action: VaultUiAction.AddToEditor) {
        if (action.files.isEmpty()) return
        val newAttachments = action.files.map { stageAttachment(it) }
        _pendingEditor.update { cur -> cur?.copy(attachments = cur.attachments + newAttachments) }
    }

    // Only files this flow wrote: a picker can hand back a person's own file, which must never be deleted.
    private fun deleteOwnTemp(path: String) {
        val name = path.substringAfterLast('/')
        if (name.startsWith(SCAN_TEMP_PREFIX) || name.startsWith(EDIT_TEMP_PREFIX)) runCatching { fileOperationsProvider.deleteTempFile(path) }
    }

    private fun deleteScanTemp(file: PlatformFile) = deleteOwnTemp(file.toString())

    private fun handleRemoveFromEditor(action: VaultUiAction.RemoveFromEditor) {
        _pendingEditor.value?.takeIf { it.isScan }?.attachments
            ?.firstOrNull { it.attachmentId == action.attachmentId }
            ?.let { (it as? AttachmentPendingFile.FileImage)?.file }
            ?.let(::deleteScanTemp)
        _pendingEditor.update { cur ->
            val remaining = cur?.attachments?.filter { it.attachmentId != action.attachmentId }
                ?: return@update null
            cur.attachments.firstOrNull { it.attachmentId == action.attachmentId }
                ?.let(::stagedFile)?.let { deleteEditCopies(listOf(it)) }
            if (remaining.isEmpty()) null else cur.copy(attachments = remaining)
        }
        if (_pendingEditor.value == null) releaseEditorShare()
    }

    private fun handleEditStagedImage(action: VaultUiAction.EditStagedImage) {
        val attachment = _pendingEditor.value?.attachments
            ?.firstOrNull { it.attachmentId == action.attachmentId } as? AttachmentPendingFile.FileImage
            ?: return
        launchEditor(
            tool = action.tool,
            readSource = { attachment.file.readBytes() },
        ) { editedBytes ->
            val tempPath = fileOperationsProvider.writeBytesToTempFile(editedBytes, EDIT_TEMP_PREFIX, fileSuffixFromBytes(editedBytes))
            editCopies += tempPath
            val replaced = AttachmentPendingFile.FileImage(
                id = action.attachmentId,
                file = platformFileFromPath(tempPath),
            )
            _pendingEditor.update { cur ->
                cur?.copy(
                    attachments = cur.attachments.map {
                        if (it.attachmentId == action.attachmentId) replaced else it
                    },
                )
            }
            deleteEditCopies(listOf(attachment.file))
            if (_pendingEditor.value?.isScan == true) deleteScanTemp(attachment.file)
        }
    }

    private fun VaultPendingEditor.stagedFiles(): List<PlatformFile> = attachments.mapNotNull(::stagedFile)

    private fun handleConfirmAddEditor(action: VaultUiAction.ConfirmAddEditor) {
        val editor = _pendingEditor.value ?: return
        imageEditNavInFlight = false
        _pendingEditor.update { null }
        val files = editor.stagedFiles()
        if (files.isEmpty()) return releaseEditorShare()
        val appendTo = editor.appendTo
        val sectionId = editor.sectionId
        if (appendTo != null) {
            onAction(VaultUiAction.AppendPages(appendTo, files, deleteSources = editor.isScan))
        } else if (sectionId != null && editor.isScan && action.entryName.isNullOrBlank()) {
            viewModelScope.launch {
                val type = try {
                    withContext(Dispatchers.Default) { classifyScan(files.map { it.readBytes() }) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    deleteSources(emptyList(), files)
                    throw e
                } catch (e: Exception) {
                    Logger.w(e, TAG) { "Classifying scanned pages failed" }
                    ScannedDocumentType.Document
                }
                onAction(VaultUiAction.AddEntryToSection(sectionId, files, getString(type.labelRes()), deleteSources = true))
            }
        } else if (sectionId != null) {
            releaseEditorShare(handleAddEntryToSection(VaultUiAction.AddEntryToSection(sectionId, files, action.entryName, deleteSources = editor.isScan)))
        }
    }

    /**
     * Re-edits an already-stored image page: downloads the payload, routes it through
     * the editor, then replaces that payload IN PLACE (same key) so page count/order
     * stay stable and the thumbnail simply refreshes.
     */
    private fun handleEditExistingPage(action: VaultUiAction.EditExistingPage) {
        launchEditor(
            tool = action.tool,
            readSource = {
                val path = vaultUploaderService.downloadPayload(action.file, action.payloadKey)?.path
                    ?: throw IllegalStateException("Failed to download page payload")
                fileOperationsProvider.readFileBytes(path)
            },
        ) { editedBytes ->
            val tempPath = fileOperationsProvider.writeBytesToTempFile(editedBytes, EDIT_TEMP_PREFIX, fileSuffixFromBytes(editedBytes))
            // Refresh the gallery thumbnail immediately from the edited local file
            // while the outbox replace propagates.
            localAttachmentStore.put(
                action.file.uniqueId,
                action.payloadKey,
                LocalAttachmentContext.Image(localFilePath = tempPath, aspectRatio = null),
            )
            val success = vaultUploaderService.replacePagePayload(
                file = action.file,
                payloadKey = action.payloadKey,
                newFilePath = tempPath,
                contentType = contentTypeFromBytes(editedBytes),
                scope = viewModelScope,
            )
            if (!success) _events.tryEmit(VaultUiEvent.Error(VaultError.EditPageFailed))
        }
    }

    /**
     * Posts the source bytes to the crop or draw result bus, emits the navigate event,
     * and feeds the single result to [onResult]. The collection runs on viewModelScope
     * so it survives the editor overlay being torn down while the crop/draw screen is
     * on top of it.
     */
    private fun launchEditor(
        tool: VaultEditorTool,
        readSource: suspend () -> ByteArray,
        onResult: suspend (ByteArray) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val bytes = readSource()
                val requestId = Uuid.random()
                when (tool) {
                    VaultEditorTool.Crop -> {
                        cropResultBus.postSource(requestId, bytes)
                        viewModelScope.launch {
                            cropResultBus.resultsFor(requestId).collect {
                                imageEditNavInFlight = false
                                onResult(it.bytes)
                            }
                        }
                        imageEditNavInFlight = true
                        _events.tryEmit(VaultUiEvent.NavigateToCropper(requestId))
                    }
                    VaultEditorTool.Draw -> {
                        drawResultBus.postSource(requestId, bytes)
                        viewModelScope.launch {
                            drawResultBus.resultsFor(requestId).collect {
                                imageEditNavInFlight = false
                                onResult(it.bytes)
                            }
                        }
                        imageEditNavInFlight = true
                        _events.tryEmit(VaultUiEvent.NavigateToDrawer(requestId))
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "Failed to open vault image editor: ${e.message}" }
                _events.tryEmit(VaultUiEvent.Error(VaultError.OpenEditorFailed))
            }
        }
    }

    // endregion

    private fun handleDeletePage(action: VaultUiAction.DeletePage) {
        val isLastPage = action.file.payloadDescriptors.size <= 1
        if (isLastPage) {
            _overlayState.update { null }
            vaultStream.removeEntry(action.file.uniqueId)
        } else {
            vaultStream.markPayloadPendingDelete(action.file.uniqueId, action.payloadKey)
            val updated = action.file.copy(
                payloadDescriptors = action.file.payloadDescriptors.filter { it.key != action.payloadKey },
            )
            vaultStream.updateOptimisticEntry(updated)
        }
        viewModelScope.launch {
            val success = vaultUploaderService.deletePage(action.file, action.payloadKey)
            if (!success) _events.tryEmit(VaultUiEvent.Error(VaultError.DeletePageFailed))
        }
    }

    private fun handleUpdateNotes(action: VaultUiAction.UpdateNotes) {
        vaultStream.updateOptimisticEntry(action.file.copy(notes = action.notes))
        viewModelScope.launch {
            val success = vaultService.updateNotes(action.file, action.notes)
            if (!success) _events.tryEmit(VaultUiEvent.Error(VaultError.SaveNotesFailed))
        }
    }

    private fun handleUpdateLabel(action: VaultUiAction.UpdateLabel) {
        val normalizedLabel = action.label?.ifBlank { null }
        vaultStream.updateOptimisticEntry(action.file.copy(label = normalizedLabel))
        viewModelScope.launch {
            val success = vaultService.updateLabel(
                uniqueId = action.file.uniqueId,
                existingName = action.file.fileName,
                newLabel = normalizedLabel,
                existingNotes = action.file.notes,
                groupId = action.file.groupId,
                versionTag = action.file.versionTag,
                keyHeader = action.file.keyHeader,
            )
            if (!success) {
                _events.tryEmit(VaultUiEvent.Error(VaultError.UpdateLabelFailed(action.file.fileName)))
            }
        }
    }

    private fun handleMoveEntryToSection(action: VaultUiAction.MoveEntryToSection) {
        val sourceSectionId = action.entry.groupId
        if (sourceSectionId == action.targetSectionId) return

        _overlayState.update { null }
        vaultStream.moveOptimisticEntry(action.entry.uniqueId, action.targetSectionId)

        viewModelScope.launch {
            val success = vaultService.moveEntryToSection(action.entry, action.targetSectionId)
            if (!success) {
                if (sourceSectionId != null) {
                    vaultStream.moveOptimisticEntry(action.entry.uniqueId, sourceSectionId)
                }
                _events.tryEmit(VaultUiEvent.Error(VaultError.MoveEntryFailed))
            }
        }
    }

    private fun handleSharePage(action: VaultUiAction.SharePage) {
        // Re-entrancy guard: a tap while this page is already downloading is a no-op, so
        // repeated taps don't queue duplicate downloads / multiple share sheets (#850).
        // onAction runs on the UI thread, so this check-then-add is effectively atomic.
        if (action.payloadKey in _preparingShareKeys.value) return
        _preparingShareKeys.update { it + action.payloadKey }
        viewModelScope.launch {
            try {
                val download = vaultUploaderService.downloadPayload(action.file, action.payloadKey)
                if (download != null) {
                    _events.tryEmit(
                        VaultUiEvent.ShareFileReady(download.path, download.name, download.contentType),
                    )
                } else {
                    _events.tryEmit(VaultUiEvent.Error(VaultError.DownloadPageFailed))
                }
            } finally {
                _preparingShareKeys.update { it - action.payloadKey }
            }
        }
    }

    /**
     * The whole entry leaves as ONE drop: every payload is decrypted to a temp path, the WebDrop
     * draft is seeded, and the screen navigates to the composer - which opens with the files
     * already picked (consume-once draft, same hand-off as the OS share sheet). Guards on
     * payloadDescriptors.size, never pageCount: a 30-page PDF is one payload, one dropped file.
     */
    private fun handleSendAsWebDrop(action: VaultUiAction.SendAsWebDrop) {
        val file = action.file
        if (file.isPending) return
        if (file.payloadDescriptors.isEmpty()) return
        if (file.payloadDescriptors.size > WebDropProtocol.MaxFilesPerDrop) {
            _events.tryEmit(
                VaultUiEvent.Error(VaultError.WebDropTooManyFiles(WebDropProtocol.MaxFilesPerDrop)),
            )
            return
        }

        // Same effectively-atomic UI-thread reasoning as handleSharePage (#850); a synthetic
        // key scopes the guard (and the gallery's spinner) to the entry, not a page.
        val guardKey = webDropGuardKey(file)
        if (guardKey in _preparingShareKeys.value) return
        _preparingShareKeys.update { it + guardKey }
        viewModelScope.launch {
            val names = file.webDropFileNames()
            val staged = mutableListOf<PickedDropFile>()
            try {
                file.payloadDescriptors.forEachIndexed { index, descriptor ->
                    val download = vaultUploaderService.downloadPayload(file, descriptor.key)
                    if (download == null) {
                        // No partial drop: reap what was already materialized and abort loudly.
                        staged.forEach { fileOperationsProvider.deleteTempFile(it.path) }
                        _events.tryEmit(VaultUiEvent.Error(VaultError.WebDropPrepareFailed))
                        return@launch
                    }
                    staged += PickedDropFile(
                        path = download.path,
                        name = names[index],
                        contentType = download.contentType,
                        size = 0,
                    )
                }
                // Seed strictly BEFORE navigating: WebDropViewModel takes the draft once
                // Route.WebDrop starts.
                webDropShareFlowState.setDraft(staged)
                _events.tryEmit(VaultUiEvent.OpenWebDrop)
            } finally {
                _preparingShareKeys.update { it - guardKey }
            }
        }
    }

    private fun handleSavePage(action: VaultUiAction.SavePage) {
        if (action.payloadKey in _preparingShareKeys.value) return
        _preparingShareKeys.update { it + action.payloadKey }
        viewModelScope.launch {
            try {
                val download = vaultUploaderService.downloadPayload(action.file, action.payloadKey)
                if (download != null) {
                    _events.tryEmit(
                        VaultUiEvent.SaveFileReady(download.path, download.name),
                    )
                } else {
                    _events.tryEmit(VaultUiEvent.Error(VaultError.DownloadPageFailed))
                }
            } finally {
                _preparingShareKeys.update { it - action.payloadKey }
            }
        }
    }

    // endregion

    // region Outbox failure observer

    private fun observeOutboxFailures() {
        val vaultDriveId = vaultLabeledDrive.drive.alias
        viewModelScope.launch {
            eventBus.events
                // Other rows on the drive (e.g. key header transforms) aren't Vault's uploads.
                .filter {
                    when (it) {
                        is BackendEvent.OutboxEvent.ItemFailed -> it.driveId == vaultDriveId && vaultStream.owns(it.uniqueId)
                        is BackendEvent.OutboxEvent.OutboxItemDropped -> it.driveId == vaultDriveId && vaultStream.owns(it.uniqueId)
                        else -> false
                    }
                }
                .collect {
                    _events.tryEmit(VaultUiEvent.Error(VaultError.OutboxUploadFailed))
                }
        }
    }

    // endregion
}

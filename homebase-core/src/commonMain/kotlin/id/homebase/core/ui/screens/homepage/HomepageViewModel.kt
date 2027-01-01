package id.homebase.core.ui.screens.homepage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.core.session.IdentityScoped
import id.homebase.core.util.FailureReason
import id.homebase.core.util.failureReason
import id.homebase.resources.MR
import id.homebase.resources.homepage_image_unreadable
import id.homebase.resources.homepage_site_unusable
import id.homebase.resources.homepage_sites_unreadable
import id.homebase.resources.homepage_templates_none
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomepageUiState(
    /** Null until the home page is read. */
    val theme: HomepageTheme? = null,
    val edited: HomepageSettings = HomepageSettings(),
    val loadFailure: FailureReason? = null,
    val saving: Boolean = false,
    /** A picked image is still being read. */
    val picking: Boolean = false,
    val changedElsewhere: Boolean = false,
    /** Null until it's read. */
    val templates: List<HomepageTemplate>? = null,
    /** Kept while the list is asked for again. */
    val templatesFailure: FailureReason? = null,
    val listing: Boolean = false,
) {
    val stored: HomepageSettings? get() = theme?.settings
    val chosenTemplate: HomepageTemplate? get() = templateOf(edited.choice)

    /** The homepage is none of what can be chosen: it has a row of its own until another one is saved. */
    val isNotOffered: Boolean
        get() = when (val now = stored?.choice) {
            null, HomepageChoice.Off -> false
            HomepageChoice.Other -> true
            is HomepageChoice.Template -> isListAnswered && templateOf(now) == null
        }

    /** Also true for a template that is not in the list: a photo may be showing there. */
    val hasCoverPhoto: Boolean
        get() = when (edited.choice) {
            HomepageChoice.Off -> false
            HomepageChoice.Other -> theme?.isFreePage == false
            is HomepageChoice.Template -> chosenTemplate?.coverPhoto ?: isListAnswered
        }

    private val isListAnswered: Boolean get() = templates != null || templatesFailure != null

    private fun templateOf(choice: HomepageChoice) = templates?.firstOrNull { it.id == (choice as? HomepageChoice.Template)?.id }

    val hasChanges: Boolean get() = stored != null && edited != stored
    val isBusy: Boolean get() = hasChanges || saving || picking
    val canSave: Boolean get() = hasChanges && !saving && !picking
}

sealed interface HomepageUiEvent {
    data object Saved : HomepageUiEvent
    data class SaveFailed(val reason: FailureReason) : HomepageUiEvent
    data class PickFailed(val reason: FailureReason) : HomepageUiEvent
    data object FormerPageLeft : HomepageUiEvent
}

/** Where saves run: past the window, but not past the identity, or one could land on the next one's home page. */
class HomepageSaves : IdentityScoped {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

class HomepageViewModel(
    private val store: HomepageStore,
    private val saveScope: CoroutineScope,
) : ViewModel(), IdentityScoped {
    private val _uiState = MutableStateFlow(HomepageUiState())
    val uiState: StateFlow<HomepageUiState> = _uiState.asStateFlow()

    // Kept until the screen is there: a save can end while another tab shows.
    private val _events = Channel<HomepageUiEvent>(Channel.BUFFERED)
    val events: Flow<HomepageUiEvent> = _events.receiveAsFlow()

    private var loading: Job? = null
    private var listing: Job? = null
    private var pick: Job? = null
    private var cleanUp: Job? = null

    /** The screen shows, or its access just came: reads the home page, unless there are edits to keep. */
    fun open() {
        loadTemplates()
        if (!_uiState.value.isBusy) load()
    }

    fun loadTemplates() {
        if (listing?.isActive == true) return
        // The answer would be dropped, or this is another try at the settings.
        if (_uiState.value.let { it.templates != null && (it.isBusy || it.theme == null) }) return
        _uiState.update { it.copy(listing = true) }
        listing = viewModelScope.launch {
            try {
                val offered = store.templates()
                // One that is picked stays there until it's saved.
                _uiState.update { (if (it.templates != null && it.isBusy) it else it.copy(templates = offered)).copy(templatesFailure = null, listing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = TAG) { "reading the website's templates failed" }
                _uiState.update { it.copy(templatesFailure = e.reason().takeIf { _ -> it.templates == null }, listing = false) }
            }
        }
    }

    fun discard() {
        pick?.cancel()
        _uiState.update { it.copy(edited = it.stored ?: it.edited, picking = false) }
    }

    fun reload() {
        pick?.cancel()
        loading?.cancel()
        _uiState.update { it.unread() }
        load()
    }

    private fun HomepageUiState.unread() = HomepageUiState(templates = templates, templatesFailure = templatesFailure, listing = listing)

    private fun load() {
        if (loading?.isActive == true) return
        _uiState.update { it.copy(loadFailure = null) }
        loading = viewModelScope.launch { refresh() }
    }

    // What came meanwhile stays: an edit, or a save's own newer read. So does what's shown when the read fails.
    private suspend fun refresh() {
        val shown = _uiState.value.theme
        read { it.theme == null || (it.theme === shown && !it.isBusy) }?.let(::deleteFormerPage)
    }

    private fun deleteFormerPage(theme: HomepageTheme) {
        if (cleanUp?.isActive == true) return
        cleanUp = saveScope.launch { if (!store.deleteFormerPage(theme)) _events.trySend(HomepageUiEvent.FormerPageLeft) }
    }

    /** Null when it failed. */
    private suspend fun read(replaces: (HomepageUiState) -> Boolean = { true }): HomepageTheme? {
        try {
            val loaded = store.load()
            currentCoroutineContext().ensureActive()
            _uiState.update { if (replaces(it)) it.unread().copy(theme = loaded, edited = loaded.settings) else it }
            return loaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Logger.w(throwable = e, tag = TAG) { "reading the home page's settings failed" }
            _uiState.update { if (it.theme == null || it.saving) it.unread().copy(loadFailure = e.reason()) else it }
            return null
        }
    }

    fun edit(change: (HomepageSettings) -> HomepageSettings) = _uiState.update {
        if (it.theme == null || it.saving) it else it.copy(edited = change(it.edited))
    }

    fun picked(read: suspend () -> HomepageImage.Picked, change: (HomepageSettings, HomepageImage) -> HomepageSettings) {
        if (_uiState.value.picking || _uiState.value.saving) return
        _uiState.update { it.copy(picking = true) }
        pick = viewModelScope.launch {
            try {
                val image = read()
                ensureActive()
                edit { change(it, image) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = TAG) { "reading the picked image failed" }
                _events.trySend(HomepageUiEvent.PickFailed(e.reason()))
            }
            // Not after a cancel: another pick may be running by then.
            _uiState.update { it.copy(picking = false) }
        }
    }

    fun save() {
        val state = _uiState.value
        val from = state.theme ?: return
        if (!state.canSave) return
        // A read still running is older than this save, whichever way it ends.
        loading?.cancel()
        _uiState.update { it.copy(saving = true) }
        saveScope.launch {
            try {
                val result = store.save(from, state.edited, state.chosenTemplate)
                if (result == HomepageSaveResult.ChangedElsewhere) {
                    _uiState.update { it.copy(changedElsewhere = true) }
                    return@launch
                }
                _events.trySend(HomepageUiEvent.Saved)
                if (result == HomepageSaveResult.FormerPageLeft) _events.trySend(HomepageUiEvent.FormerPageLeft)
                // What was read is out of date now: its version tag, and where its images are.
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = TAG) { "saving the home page's settings failed" }
                _events.trySend(HomepageUiEvent.SaveFailed(e.reason()))
                if (e is FormerPageMayBeLeft) _events.trySend(HomepageUiEvent.FormerPageLeft)
            } finally {
                _uiState.update { it.copy(saving = false) }
            }
        }
    }

    fun keepEditing() = _uiState.update { it.copy(changedElsewhere = false) }
}

private fun Exception.reason(): FailureReason = when (this) {
    is FormerPageMayBeLeft -> cause.reason()
    is NoTemplates -> FailureReason.Known(MR.string.homepage_templates_none)
    is UnreadableImage -> FailureReason.Known(MR.string.homepage_image_unreadable)
    is UnusableSite -> FailureReason.Known(MR.string.homepage_site_unusable)
    is UnreadableSites -> FailureReason.Known(MR.string.homepage_sites_unreadable)
    else -> failureReason()
}

private const val TAG = "Homepage"

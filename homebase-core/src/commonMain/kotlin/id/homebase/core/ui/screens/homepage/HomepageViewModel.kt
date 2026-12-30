package id.homebase.core.ui.screens.homepage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.core.util.FailureReason
import id.homebase.core.util.failureReason
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomepageUiState(
    /** Null until the home page is read. */
    val stored: HomepageSettings? = null,
    val edited: HomepageSettings = HomepageSettings(),
    val loadFailure: FailureReason? = null,
    val saving: Boolean = false,
    /** The home page was changed elsewhere since it was read, so the save was refused. */
    val changedElsewhere: Boolean = false,
) {
    val hasChanges: Boolean get() = stored != null && edited != stored
    val canSave: Boolean get() = hasChanges && !saving
}

sealed interface HomepageUiEvent {
    data object Saved : HomepageUiEvent
    data class SaveFailed(val reason: FailureReason) : HomepageUiEvent
    data class PickFailed(val reason: FailureReason) : HomepageUiEvent
}

class HomepageViewModel(
    private val store: HomepageStore,
    /** A save finishes even if the screen goes. */
    private val saveScope: CoroutineScope,
) : ViewModel() {
    private val _uiState = MutableStateFlow(HomepageUiState())
    val uiState: StateFlow<HomepageUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<HomepageUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<HomepageUiEvent> = _events.asSharedFlow()

    private var theme: HomepageTheme? = null
    private var loading = false

    /** The screen shows, or its access just came: reads the home page unless it's there, so a return keeps the edits. */
    fun open() {
        if (theme == null) load()
    }

    /** Reads the home page again, dropping the edits. */
    fun reload() {
        theme = null
        _uiState.update { HomepageUiState() }
        load()
    }

    private fun load() {
        if (loading) return
        loading = true
        _uiState.update { it.copy(loadFailure = null) }
        viewModelScope.launch {
            try {
                read()
            } finally {
                loading = false
            }
        }
    }

    private suspend fun read() {
        try {
            show(store.load())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = TAG) { "reading the home page's settings failed" }
            _uiState.update { HomepageUiState(loadFailure = e.failureReason()) }
        }
    }

    private fun show(loaded: HomepageTheme) {
        theme = loaded
        _uiState.update { HomepageUiState(stored = loaded.settings, edited = loaded.settings) }
    }

    fun edit(change: (HomepageSettings) -> HomepageSettings) = _uiState.update {
        if (it.stored == null || it.saving) it else it.copy(edited = change(it.edited))
    }

    fun picked(read: suspend () -> ByteArray, change: (HomepageSettings, HomepageImage) -> HomepageSettings) {
        viewModelScope.launch {
            try {
                val image = HomepageImage.Picked(read())
                edit { change(it, image) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = TAG) { "reading the picked image failed" }
                _events.tryEmit(HomepageUiEvent.PickFailed(e.failureReason()))
            }
        }
    }

    fun save() {
        val from = theme ?: return
        val state = _uiState.value
        if (!state.canSave) return
        _uiState.update { it.copy(saving = true) }
        saveScope.launch {
            try {
                if (!store.save(from, state.edited)) {
                    _uiState.update { it.copy(changedElsewhere = true) }
                    return@launch
                }
                _events.tryEmit(HomepageUiEvent.Saved)
                // What was read is out of date now: its version tag, and where its images are.
                theme = null
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = TAG) { "saving the home page's settings failed" }
                _events.tryEmit(HomepageUiEvent.SaveFailed(e.failureReason()))
            } finally {
                _uiState.update { it.copy(saving = false) }
            }
        }
    }

    fun keepEditing() = _uiState.update { it.copy(changedElsewhere = false) }
}

private const val TAG = "Homepage"

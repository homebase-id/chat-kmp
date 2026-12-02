package id.homebase.core.ui.screens.filesync

import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** Files shared from another app, held until the Filesync screen has asked which folder they go to. */
class FilesyncShareFlowState {

    private val _pending = MutableStateFlow<List<PlatformFile>?>(null)

    val pending: StateFlow<List<PlatformFile>?> = _pending.asStateFlow()

    fun setDraft(files: List<PlatformFile>) {
        _pending.value = files.takeIf { it.isNotEmpty() }
    }

    fun consume(): List<PlatformFile>? = _pending.getAndUpdate { null }

    fun clear() {
        _pending.value = null
    }
}

package id.homebase.core.ui.screens.vault

import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** Files shared into Vault: images go through the add editor, documents are added directly. */
data class VaultShareDraft(val images: List<PlatformFile>, val documents: List<PlatformFile>)

/** In-memory hand-off from the share router to [VaultScreen]; identity-scoped, so cleared on identity switch. */
class VaultShareFlowState {

    private val _pending = MutableStateFlow<VaultShareDraft?>(null)

    val pending: StateFlow<VaultShareDraft?> = _pending.asStateFlow()

    fun setDraft(draft: VaultShareDraft) {
        _pending.value = draft.takeIf { it.images.isNotEmpty() || it.documents.isNotEmpty() }
    }

    fun consume(): VaultShareDraft? = _pending.getAndUpdate { null }

    fun clear() {
        _pending.value = null
    }
}

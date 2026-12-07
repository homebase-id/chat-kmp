package id.homebase.core.ui.screens.vault

import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** Files shared into Vault: images go through the add editor, documents are added directly. [share] owns their staged copies. */
data class VaultShareDraft(val images: List<PlatformFile>, val documents: List<PlatformFile>, val share: SharedContentDescriptor)

/** Hand-off from the share router to [VaultScreen], taken once. A replaced or cleared draft has its share cleaned up. */
class VaultShareFlowState(private val shares: ShareContentProcessor) {

    private val _pending = MutableStateFlow<VaultShareDraft?>(null)

    val pending: StateFlow<VaultShareDraft?> = _pending.asStateFlow()

    fun setDraft(draft: VaultShareDraft) {
        _pending.getAndUpdate { draft }?.let { shares.cleanup(it.share) }
    }

    fun consume(): VaultShareDraft? = _pending.getAndUpdate { null }

    fun clear() {
        consume()?.let { shares.cleanup(it.share) }
    }
}

package id.homebase.core.ui.screens.vault

import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.ShareDraft
import io.github.vinceglb.filekit.PlatformFile

/** Images go through the add editor, documents are added directly. */
data class VaultSharedFile(val file: PlatformFile, val isImage: Boolean)

/** Files shared from another app, held until the Vault screen has asked which section they go to. */
class VaultShareFlowState(shares: ShareContentProcessor) : ShareDraft<VaultSharedFile>(shares)

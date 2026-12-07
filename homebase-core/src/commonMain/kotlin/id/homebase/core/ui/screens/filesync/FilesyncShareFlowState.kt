package id.homebase.core.ui.screens.filesync

import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.ShareDraft
import io.github.vinceglb.filekit.PlatformFile

/** Files shared from another app, held until the Filesync screen has asked which folder they go to. */
class FilesyncShareFlowState(shares: ShareContentProcessor) : ShareDraft<PlatformFile>(shares)

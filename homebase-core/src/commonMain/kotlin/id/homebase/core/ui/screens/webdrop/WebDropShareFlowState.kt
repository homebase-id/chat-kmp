package id.homebase.core.ui.screens.webdrop

import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.ShareDraft
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile

/** Shared files materialized to real paths, held until the WebDrop composer opens with them picked. */
class WebDropShareFlowState(shares: ShareContentProcessor) : ShareDraft<PickedDropFile>(shares)

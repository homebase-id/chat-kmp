package id.homebase.core.ui.screens.webdrop

import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * In-memory hand-off from the platform share sheet into the WebDrop composer.
 * The share flow materializes the shared files to real paths, seeds this, and
 * deep-links into `Route.WebDrop`; [WebDropViewModel] consumes the draft once
 * that screen starts and opens the compose sheet with the files already picked.
 *
 * Consume-once by design — unlike the moments draft there is no second screen
 * that needs to rehydrate from it, and a stale draft must never resurface on a
 * later, unrelated visit to the WebDrop screen. A Koin singleton, so it is
 * [clear]ed on identity switch alongside the other WebDrop singletons.
 */
class WebDropShareFlowState(private val shares: ShareContentProcessor) {

    /** [share] is the incoming share the files came from: whoever ends up with the draft cleans it up. */
    data class Draft(val files: List<PickedDropFile>, val share: SharedContentDescriptor? = null)

    private val _pending = MutableStateFlow<Draft?>(null)

    val pending: StateFlow<Draft?> = _pending.asStateFlow()

    fun setDraft(files: List<PickedDropFile>, share: SharedContentDescriptor? = null) {
        _pending.getAndUpdate { Draft(files, share).takeIf { files.isNotEmpty() } }?.share?.let(shares::cleanup)
    }

    /** Returns the seeded draft and forgets it. */
    fun consume(): Draft? = _pending.getAndUpdate { null }

    fun clear() {
        consume()?.share?.let(shares::cleanup)
    }
}

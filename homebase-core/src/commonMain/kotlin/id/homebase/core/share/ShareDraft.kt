package id.homebase.core.share

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Files a share hands to one app's screen, taken once the user has picked where they go: one that
 * waited through the app's set up is asked about on a later visit. Each app's subclass is a Koin
 * singleton, cleared on logout.
 */
open class ShareDraft<T>(private val shares: ShareContentProcessor) {

    /** [share] is the incoming share the files came from: whoever takes the draft cleans it up. */
    data class Draft<T>(val files: List<T>, val share: SharedContentDescriptor? = null)

    private val _pending = MutableStateFlow<Draft<T>?>(null)

    val pending: StateFlow<Draft<T>?> = _pending.asStateFlow()

    fun setDraft(files: List<T>, share: SharedContentDescriptor? = null) {
        _pending.getAndUpdate { Draft(files, share).takeIf { files.isNotEmpty() } }?.share?.let(shares::cleanup)
    }

    fun consume(): Draft<T>? = _pending.getAndUpdate { null }

    fun clear() {
        consume()?.share?.let(shares::cleanup)
    }
}

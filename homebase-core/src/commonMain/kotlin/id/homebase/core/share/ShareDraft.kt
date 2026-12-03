package id.homebase.core.share

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Files a share hands to one app's screen, taken once when that screen starts: a stale draft must
 * never resurface on a later, unrelated visit. Each app's subclass is a Koin singleton, cleared on
 * identity switch.
 */
open class ShareDraft<T> {

    private val _pending = MutableStateFlow<List<T>?>(null)

    val pending: StateFlow<List<T>?> = _pending.asStateFlow()

    fun setDraft(files: List<T>) {
        _pending.value = files.takeIf { it.isNotEmpty() }
    }

    fun consume(): List<T>? = _pending.getAndUpdate { null }

    fun clear() {
        _pending.value = null
    }
}

package id.homebase.core.moments

import id.homebase.api.sync.database.DatabaseManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.uuid.Uuid

class MomentsPreferences(private val databaseManager: DatabaseManager) {

    private val keyValue get() = databaseManager.keyValue

    // Wide layouts only; null until the user drags the divider, so the default tracks the window.
    private val _feedPaneWidthDp = MutableStateFlow(readFeedPaneWidthDp())
    val feedPaneWidthDp: StateFlow<Float?> = _feedPaneWidthDp.asStateFlow()

    fun reset() {
        _feedPaneWidthDp.value = readFeedPaneWidthDp()
    }

    suspend fun setFeedPaneWidthDp(value: Float) {
        if (_feedPaneWidthDp.value == value) return
        keyValue.upsertValue(FEED_PANE_WIDTH_KEY, value.toString().encodeToByteArray())
        _feedPaneWidthDp.value = value
    }

    private fun readFeedPaneWidthDp(): Float? = runCatching {
        keyValue.selectByKeyBootstrapSync(FEED_PANE_WIDTH_KEY) { _, data -> data }
    }.getOrNull()?.decodeToString()?.toFloatOrNull()

    companion object {
        // Stable namespace for Moments. Vault owns 0a01xx; Moments is the next free slot.
        // Retired, never reuse: 0a0201 (activated), 0a0202 (the Moments app's bar icon), 0a0203 (its view mode), 0a0205 (old moments copied into Photos),
        // 0a0206 (the notice about where moments went was shown).
        val FEED_PANE_WIDTH_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0204")
    }
}

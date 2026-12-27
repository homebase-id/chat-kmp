package id.homebase.core.moments

import id.homebase.api.sync.database.DatabaseManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.uuid.Uuid

class MomentsPreferences(private val databaseManager: DatabaseManager) {

    private val keyValue get() = databaseManager.keyValue

    private val _viewMode = MutableStateFlow(readViewMode())
    val viewMode: StateFlow<MomentsViewMode> = _viewMode.asStateFlow()

    // Wide layouts only; null until the user drags the divider, so the default tracks the window.
    private val _feedPaneWidthDp = MutableStateFlow(readFeedPaneWidthDp())
    val feedPaneWidthDp: StateFlow<Float?> = _feedPaneWidthDp.asStateFlow()

    fun reset() {
        _viewMode.value = readViewMode()
        _feedPaneWidthDp.value = readFeedPaneWidthDp()
    }

    suspend fun setViewMode(value: MomentsViewMode) {
        if (_viewMode.value == value) return
        keyValue.upsertValue(VIEW_MODE_KEY, value.name.encodeToByteArray())
        _viewMode.value = value
    }

    suspend fun setFeedPaneWidthDp(value: Float) {
        if (_feedPaneWidthDp.value == value) return
        keyValue.upsertValue(FEED_PANE_WIDTH_KEY, value.toString().encodeToByteArray())
        _feedPaneWidthDp.value = value
    }

    private fun readFeedPaneWidthDp(): Float? = runCatching {
        keyValue.selectByKeyBootstrapSync(FEED_PANE_WIDTH_KEY) { _, data -> data }
    }.getOrNull()?.decodeToString()?.toFloatOrNull()

    private fun readViewMode(): MomentsViewMode {
        val bytes: ByteArray = runCatching {
            keyValue.selectByKeyBootstrapSync(VIEW_MODE_KEY) { _, data -> data }
        }.getOrNull() ?: return MomentsViewMode.Timeline
        if (bytes.isEmpty()) return MomentsViewMode.Timeline
        val name = bytes.decodeToString()
        return MomentsViewMode.entries.firstOrNull { it.name == name }
            ?: MomentsViewMode.Timeline
    }

    companion object {
        // Stable namespace for Moments. Vault owns 0a01xx; Moments is the next free slot.
        // Retired, never reuse: 0a0201 (activated), 0a0202 (the Moments app's bar icon), 0a0205 (old moments copied into Photos),
        // 0a0206 (the notice about where moments went was shown).
        val VIEW_MODE_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0203")
        val FEED_PANE_WIDTH_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0204")
    }
}

/**
 * How the moments feed is ordered.
 *
 * - [Timeline] sorts by the file's server-side creation timestamp — i.e. when
 *   the post was published. This is the default; new posts always land at the
 *   top regardless of when the photo was originally taken.
 * - [Album] sorts by `userDate` (EXIF "captured at" when available, falling
 *   back to the post timestamp) — useful for browsing a photo-album-style view
 *   ordered by when the moments actually happened.
 * - [Reels] is an immersive full-screen vertical-pager browse of the same
 *   posts (Instagram-Reels style), ordered like [Timeline] (newest posted
 *   first). It's the same per-page detail experience reached by tapping a
 *   moment, surfaced as a standing view mode rather than a navigation push.
 */
enum class MomentsViewMode {
    Timeline,
    Album,
    Reels,
}

/**
 * Album-view zoom level. Controls both the grid density (more columns per
 * higher zoom-out level) and the date-group granularity (Day → Month → Year).
 *
 * Session-only state — intentionally not persisted alongside [MomentsViewMode].
 * View mode is a long-lived user preference ("I prefer Album mode"); the zoom
 * level is browsing state that should reset to the most detailed view each
 * time the user lands on the Album.
 */
enum class MomentsAlbumZoom {
    Day,
    Month,
    Year,
}

package id.homebase.core.filesync

import id.homebase.api.sync.database.DatabaseManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.uuid.Uuid

class FilesyncPreferences(private val databaseManager: DatabaseManager) {

    private val keyValue get() = databaseManager.keyValue

    private val _iconVisible = MutableStateFlow(readBoolean(ICON_VISIBLE_KEY))
    val iconVisible: StateFlow<Boolean> = _iconVisible.asStateFlow()

    /** Whether Shared with me offers "Sync to my computers" for each person. */
    private val _syncSharedOffered = MutableStateFlow(readBoolean(SYNC_SHARED_KEY))
    val syncSharedOffered: StateFlow<Boolean> = _syncSharedOffered.asStateFlow()

    fun reset() {
        _iconVisible.value = readBoolean(ICON_VISIBLE_KEY)
        _syncSharedOffered.value = readBoolean(SYNC_SHARED_KEY)
    }

    suspend fun setIconVisible(value: Boolean) {
        if (_iconVisible.value == value) return
        keyValue.upsertValue(ICON_VISIBLE_KEY, byteArrayOf(if (value) 1 else 0))
        _iconVisible.value = value
    }

    suspend fun setSyncSharedOffered(value: Boolean) {
        if (_syncSharedOffered.value == value) return
        keyValue.upsertValue(SYNC_SHARED_KEY, byteArrayOf(if (value) 1 else 0))
        _syncSharedOffered.value = value
    }

    suspend fun lastSaveFolder(): ByteArray? = keyValue.selectByKey(LAST_SAVE_FOLDER_KEY)?.data_?.takeIf { it.isNotEmpty() }

    suspend fun setLastSaveFolder(encoded: ByteArray) {
        keyValue.upsertValue(LAST_SAVE_FOLDER_KEY, encoded)
    }

    // Bootstrap-only sync read, as in VaultPreferences: commonMain has no runBlocking on wasmJs.
    private fun readBoolean(key: Uuid): Boolean {
        val bytes = runCatching {
            keyValue.selectByKeyBootstrapSync(key) { _, data -> data }
        }.getOrNull()
        return if (bytes == null || bytes.isEmpty()) false else bytes[0].toInt() != 0
    }

    companion object {
        val ICON_VISIBLE_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0a02")
        val LAST_SAVE_FOLDER_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0a03")
        // In the developer flags' range: it was one, and installs keep what they set.
        val SYNC_SHARED_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0903")
    }
}

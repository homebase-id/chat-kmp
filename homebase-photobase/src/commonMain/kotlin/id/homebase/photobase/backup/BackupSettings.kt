package id.homebase.photobase.backup

import id.homebase.api.image.MediaQuality
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

@Serializable
data class BackupSettings(
    val enabled: Boolean = false,
    val albumIds: Set<String> = emptySet(),
    val wifiOnly: Boolean = true,
    val videosOnCellular: Boolean = false,
    val chargingOnly: Boolean = false,
    val keepPhoneCool: Boolean = true,
    val pushIntervalMs: Long = DEFAULT_PUSH_INTERVAL.inWholeMilliseconds,
    /** "Only back up new items from now": older assets become SKIPPED. Null backs up everything. */
    val onlyNewFromMs: Long? = null,
    /** The order of the first backup of a library. After that, new photos always go first. */
    val newestFirst: Boolean = true,
    val photoQuality: MediaQuality = MediaQuality.ORIGINAL,
    /** At Original, the video as recorded plus a 1080p copy to play (UPLOADS.md section 3.6). */
    val videoQuality: MediaQuality = MediaQuality.HD,
    /** Set while Photos isn't installed, so only a new install asks the owner to confirm the qualities. */
    val qualityUnconfirmed: Boolean = false,
    /** Device albums whose photos go on the timeline; any other album's go into its own phone folder by default. */
    val timelineAlbumIds: Set<String> = emptySet(),
    /** Device albums the owner sent to their phone folder where the default is the library (see [showsInLibrary]). */
    val folderAlbumIds: Set<String> = emptySet(),
) {
    fun allowsMoreOnCellularThan(before: BackupSettings): Boolean =
        (before.wifiOnly && !wifiOnly) || (!before.videosOnCellular && videosOnCellular)

    companion object {
        val DEFAULT_PUSH_INTERVAL: Duration = 1.hours
        val MIN_PUSH_INTERVAL: Duration = 30.minutes
    }
}

/** Per identity: lives in KeyValue, which logout wipes. */
class BackupSettingsStore(private val databaseManager: DatabaseManager) {
    private val keyValue get() = databaseManager.keyValue

    /** The last read failed, so [settings] holds defaults rather than what's stored. Declared before the first read. */
    @Volatile
    var readFailed = false
        private set

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<BackupSettings> = _settings.asStateFlow()

    fun reset() {
        _settings.value = read()
    }

    private val writes = Mutex()

    /** One at a time, each on the last one's result: returns the settings before and after this one. */
    suspend fun update(transform: (BackupSettings) -> BackupSettings): Pair<BackupSettings, BackupSettings> = writes.withLock {
        val before = _settings.value
        val next = transform(before).let {
            it.copy(pushIntervalMs = it.pushIntervalMs.coerceAtLeast(BackupSettings.MIN_PUSH_INTERVAL.inWholeMilliseconds))
        }
        keyValue.upsertValue(SETTINGS_KEY, OdinSystemSerializer.serialize(next).encodeToByteArray())
        readFailed = false
        _settings.value = next
        before to next
    }

    // Bootstrap-only sync read, as in VaultPreferences: commonMain has no runBlocking on wasmJs.
    private fun read(): BackupSettings {
        val read = runCatching { keyValue.selectByKeyBootstrapSync(SETTINGS_KEY) { _, data -> data } }
        readFailed = read.isFailure
        val bytes = read.getOrNull()
        if (bytes == null || bytes.isEmpty()) return BackupSettings()
        return OdinSystemSerializer.deserialize(bytes.decodeToString())
    }

    private companion object {
        val SETTINGS_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0a01")
    }
}

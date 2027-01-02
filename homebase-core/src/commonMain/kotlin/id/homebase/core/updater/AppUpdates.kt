package id.homebase.core.updater

import co.touchlab.kermit.Logger
import id.homebase.api.storage.SharedPreferences
import id.homebase.core.util.PlatformInfo
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How loudly the app asks for an update: more the longer this install has been behind. */
enum class UpdatePrompt { None, Strip, Card, Dialog, Required }

/** The app's one answer to "is an update available?"; every check publishes it to every surface. */
class AppUpdates(
    private val updateAppManager: UpdateAppManager,
    private val minimumBuilds: MinimumBuilds,
    private val platformInfo: PlatformInfo,
    private val clock: Clock = Clock.System,
) {
    private val _latest = MutableStateFlow<UpdateAppModel?>(null)
    val latest: StateFlow<UpdateAppModel?> = _latest.asStateFlow()

    private val _prompt = MutableStateFlow(UpdatePrompt.None)
    val prompt: StateFlow<UpdatePrompt> = _prompt.asStateFlow()

    // Checks overlap, and one that started earlier mustn't replace a later one's answer.
    private var started = 0
    private var answered = 0

    val downloadPageUrl: String? get() = updateAppManager.downloadPageUrl

    suspend fun check(): UpdateAppModel {
        val turn = ++started
        val model = updateAppManager.checkForUpdate()
        // Some platforms answer a cancelled check with an error, which would take the prompt away.
        currentCoroutineContext().ensureActive()
        if (turn < answered) return model
        val installed = platformInfo.versionName
        fun optional() = if (model.canOfferUpdate) promptAfter(timeBehind(installed)) else UpdatePrompt.None
        // Shown without waiting for the minimum builds; a required update stays up until they answer.
        if (_prompt.value != UpdatePrompt.Required) _prompt.value = optional()
        _latest.value = model
        val required = isRequired(model, installed)
        if (turn < answered) return model
        answered = turn
        // Worked out again: "Later" may have been tapped meanwhile.
        _prompt.value = if (required) UpdatePrompt.Required else optional()
        return model
    }

    suspend fun download(): UpdateResult = updateAppManager.downloadUpdate()

    /** "Later": back to the strip for a while. A required update has none. */
    fun later() {
        val pause = when (_prompt.value) {
            UpdatePrompt.Card -> CARD_PAUSE
            UpdatePrompt.Dialog -> DIALOG_PAUSE
            else -> return
        }
        SharedPreferences.putLong(KEY_PAUSED_UNTIL_MS, (clock.now() + pause).toEpochMilliseconds())
        _prompt.value = UpdatePrompt.Strip
    }

    private suspend fun isRequired(model: UpdateAppModel, installedVersion: String): Boolean {
        if (!model.updateAvailable) return false
        val platform = updateAppManager.minimumBuildPlatform ?: return false
        val installed = buildNumber(installedVersion) ?: return false
        val offered = buildNumber(model.versionName) ?: return false
        val minimum = minimumBuilds.minimumFor(platform) ?: return false
        if (installed >= minimum) return false
        Logger.i(tag = TAG) { "build $installed is below the minimum $minimum, $offered is offered" }
        // Asking for a build the store doesn't have yet would lock the user out.
        return offered >= minimum
    }

    private fun promptAfter(behind: Duration): UpdatePrompt = when {
        behind < CARD_AFTER -> UpdatePrompt.Strip
        clock.now().toEpochMilliseconds() < SharedPreferences.getLong(KEY_PAUSED_UNTIL_MS) -> UpdatePrompt.Strip
        behind < DIALOG_AFTER -> UpdatePrompt.Card
        else -> UpdatePrompt.Dialog
    }

    // Keyed by the installed version, so updating restarts the clock and a newer release on top doesn't.
    private fun timeBehind(installedVersion: String): Duration {
        val now = clock.now().toEpochMilliseconds()
        if (SharedPreferences.getString(KEY_BEHIND_VERSION) != installedVersion) {
            SharedPreferences.putString(KEY_BEHIND_VERSION, installedVersion)
            SharedPreferences.putLong(KEY_BEHIND_SINCE_MS, now)
        }
        return (now - SharedPreferences.getLong(KEY_BEHIND_SINCE_MS)).milliseconds
    }

    internal companion object {
        private const val TAG = "AppUpdates"
        const val KEY_BEHIND_VERSION = "app_update_behind_version"
        const val KEY_BEHIND_SINCE_MS = "app_update_behind_since_ms"
        const val KEY_PAUSED_UNTIL_MS = "app_update_paused_until_ms"
        private val CARD_AFTER = 2.days
        private val DIALOG_AFTER = 7.days
        private val CARD_PAUSE = 2.days
        private val DIALOG_PAUSE = 1.days
    }
}

val UpdateAppModel?.canOfferUpdate: Boolean
    get() = this != null && updateAvailable && canUpdate

/** The last part of a version: 1951 for "1.4.1951", and for Android's bare version code "1951". */
internal fun buildNumber(version: String?): Int? = version?.substringAfterLast('.')?.toIntOrNull()

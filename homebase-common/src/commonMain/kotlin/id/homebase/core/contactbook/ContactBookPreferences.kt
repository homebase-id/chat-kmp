package id.homebase.core.contactbook

import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.ui.navigation.BottomBarDefaultsMigration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.uuid.Uuid

/**
 * Device-local runtime flags for the Contact Book add-on, backed by the
 * encrypted key/value store. Modeled on
 * [id.homebase.core.vault.VaultPreferences] but without an `activated` flag —
 * the Contacts drive is mandatory (always mounted/synced), so there is no
 * extend-permissions / drive-activation step. [iconVisible] toggles the
 * bottom-bar icon, which is on by default and can be hidden in Settings.
 *
 * UUID namespace: `0a04xx` (claimed by Contact Book — see ADDING_ADDON_APPS.md).
 */
class ContactBookPreferences(
    private val databaseManager: DatabaseManager,
    private val migrationScope: CoroutineScope? = null,
) {

    private val keyValue get() = databaseManager.keyValue

    private val _iconVisible = MutableStateFlow(BottomBarDefaultsMigration.resolveContactBookIconVisible(databaseManager, migrationScope))
    val iconVisible: StateFlow<Boolean> = _iconVisible.asStateFlow()

    fun reset() {
        _iconVisible.value = BottomBarDefaultsMigration.resolveContactBookIconVisible(databaseManager, migrationScope)
    }

    suspend fun setIconVisible(value: Boolean) {
        if (_iconVisible.value == value) return
        keyValue.upsertValue(ICON_VISIBLE_KEY, encode(value))
        _iconVisible.value = value
    }

    private fun readBoolean(key: Uuid, default: Boolean): Boolean {
        val bytes: ByteArray = runCatching {
            keyValue.selectByKeyBootstrapSync(key) { _, data -> data }
        }.getOrNull() ?: return default
        return if (bytes.isEmpty()) default else bytes[0].toInt() != 0
    }

    private fun encode(value: Boolean): ByteArray = byteArrayOf(if (value) 1 else 0)

    companion object {
        // 0a0401 was the (removed) first-run intro flag — left unused, not reassigned.
        val ICON_VISIBLE_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0402")
        // 0a0403 was the (removed) biometrics flag — left unused, not reassigned.
    }
}

package id.homebase.api.sync.database

import app.cash.sqldelight.db.SqlDriver
import kotlin.uuid.Uuid

class ContactKeysWrapper(
    driver: SqlDriver,
    contactKeySetAdapter: ContactKeySet.Adapter,
    contactKeyAdapter: ContactKey.Adapter,
    private val databaseManager: DatabaseManager,
) {
    private val delegate = ContactKeysQueries(driver, contactKeyAdapter, contactKeySetAdapter)

    suspend fun driveKeys(identityId: Uuid, odinIds: Collection<String>, appSlug: String, driveSlug: String): List<ContactKey> =
        databaseManager.readValue("contactKeys.driveKeys") {
            delegate.selectDriveKeys(identityId, odinIds, appSlug, driveSlug).executeAsList()
        }

    suspend fun held(identityId: Uuid, odinIds: Collection<String>): Set<String> =
        databaseManager.readValue("contactKeys.held") {
            delegate.selectHeld(identityId, odinIds).executeAsList().toSet()
        }

    suspend fun allHeld(identityId: Uuid): List<String> =
        databaseManager.readValue("contactKeys.allHeld") { delegate.selectAllHeld(identityId).executeAsList() }

    suspend fun versionTags(identityId: Uuid, odinIds: Collection<String>): Map<String, Uuid?> =
        databaseManager.readValue("contactKeys.versionTags") {
            delegate.selectVersionTags(identityId, odinIds).executeAsList()
        }.associate { it.odinId to it.fileVersionTag }

    suspend fun replace(identityId: Uuid, odinId: String, fileVersionTag: Uuid?, fetched: Long, keys: List<ContactKey>) {
        databaseManager.withWriteTransaction {
            delegate.deleteKeys(identityId, odinId)
            keys.forEach { delegate.insertKey(it) }
            delegate.upsertSet(identityId, odinId, fileVersionTag, fetched)
        }
    }

    suspend fun delete(identityId: Uuid, odinId: String) {
        databaseManager.withWriteTransaction {
            delegate.deleteKeys(identityId, odinId)
            delegate.deleteSet(identityId, odinId)
        }
    }
}

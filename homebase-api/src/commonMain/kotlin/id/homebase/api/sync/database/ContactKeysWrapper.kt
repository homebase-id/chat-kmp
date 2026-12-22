package id.homebase.api.sync.database

import app.cash.sqldelight.db.SqlDriver
import id.homebase.api.client.contacts.ContactKeyStore
import kotlin.uuid.Uuid

class ContactKeysWrapper(
    driver: SqlDriver,
    contactKeySetAdapter: ContactKeySet.Adapter,
    contactKeyAdapter: ContactKey.Adapter,
    private val databaseManager: DatabaseManager,
) : ContactKeyStore {
    private val delegate = ContactKeysQueries(driver, contactKeyAdapter, contactKeySetAdapter)

    override suspend fun driveKeys(identityId: Uuid, odinIds: Collection<String>, appSlug: String, driveSlug: String): List<ContactKey> =
        databaseManager.readValue("contactKeys.driveKeys") {
            delegate.selectDriveKeys(identityId, odinIds, appSlug, driveSlug).executeAsList()
        }

    override suspend fun held(identityId: Uuid, odinIds: Collection<String>): Set<String> =
        databaseManager.readValue("contactKeys.held") {
            delegate.selectHeld(identityId, odinIds).executeAsList().toSet()
        }

    override suspend fun versionTag(identityId: Uuid, odinId: String): Uuid? =
        databaseManager.readValue("contactKeys.versionTag") {
            delegate.selectVersionTag(identityId, odinId).executeAsOneOrNull()?.fileVersionTag
        }

    override suspend fun replace(identityId: Uuid, odinId: String, fileVersionTag: Uuid?, fetched: Long, keys: List<ContactKey>) {
        databaseManager.withWriteTransaction {
            delegate.deleteKeys(identityId, odinId)
            keys.forEach { delegate.insertKey(it) }
            delegate.upsertSet(identityId, odinId, fileVersionTag, fetched)
        }
    }

    override suspend fun delete(identityId: Uuid, odinId: String) {
        databaseManager.withWriteTransaction {
            delegate.deleteKeys(identityId, odinId)
            delegate.deleteSet(identityId, odinId)
        }
    }
}

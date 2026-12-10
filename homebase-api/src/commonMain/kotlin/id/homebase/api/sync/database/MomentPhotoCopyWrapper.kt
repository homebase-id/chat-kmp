package id.homebase.api.sync.database

import app.cash.sqldelight.db.SqlDriver

class MomentPhotoCopyWrapper(
    driver: SqlDriver,
    private val databaseManager: DatabaseManager,
) {
    private val delegate = MomentPhotoCopyQueries(driver)

    suspend fun isHandled(momentId: String, payloadKey: String): Boolean =
        databaseManager.readValue("momentPhotoCopy.isHandled") {
            (delegate.isHandled(momentId, payloadKey).executeAsOneOrNull() ?: 0L) > 0L
        }

    suspend fun markHandled(momentId: String, payloadKey: String) {
        databaseManager.withWriteValue { delegate.markHandled(momentId, payloadKey) }
    }

    suspend fun deleteAll() {
        databaseManager.withWriteValue { delegate.deleteAll() }
    }
}

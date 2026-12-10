package id.homebase.api.sync.database

import app.cash.sqldelight.db.SqlDriver

class AutoSavedMediaWrapper(
    driver: SqlDriver,
    private val databaseManager: DatabaseManager,
) {
    private val delegate = AutoSavedMediaQueries(driver)

    suspend fun isSaved(fileId: String, payloadKey: String): Boolean =
        databaseManager.readValue("autoSavedMedia.isSaved") {
            (delegate.isSaved(fileId, payloadKey).executeAsOneOrNull() ?: 0L) > 0L
        }

    /** Each (fileId, payloadKey) saved for [fileIds]. */
    suspend fun savedIn(fileIds: List<String>): List<Pair<String, String>> =
        databaseManager.readValue("autoSavedMedia.savedIn") {
            fileIds.chunked(MAX_IDS_PER_QUERY).flatMap { chunk -> delegate.savedIn(chunk).executeAsList().map { it.fileId to it.payloadKey } }
        }

    suspend fun markSaved(fileId: String, payloadKey: String) {
        databaseManager.withWriteValue { delegate.markSaved(fileId, payloadKey) }
    }

    suspend fun deleteAll() {
        databaseManager.withWriteValue { delegate.deleteAll() }
    }

    private companion object {
        // Under SQLite's bound-variable limit.
        const val MAX_IDS_PER_QUERY = 500
    }
}

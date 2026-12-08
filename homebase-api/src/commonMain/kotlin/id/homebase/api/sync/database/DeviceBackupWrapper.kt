package id.homebase.api.sync.database

import app.cash.sqldelight.db.SqlDriver

/** The photo backup ledger and checkpoints; the state machine over them lives in homebase-photobase. */
class DeviceBackupWrapper(
    driver: SqlDriver,
    private val databaseManager: DatabaseManager,
) {
    private val assets = DeviceBackupAssetQueries(driver)
    private val checkpoints = BackupCheckpointQueries(driver)

    /** Atomic: the block's writes all land or none do. */
    suspend fun inTransaction(block: DeviceBackupAssetQueries.() -> Unit) {
        databaseManager.withWriteTransaction { assets.block() }
    }

    suspend fun selectAll(): List<DeviceBackupAsset> =
        databaseManager.readValue("deviceBackup.selectAll") { assets.selectAll().executeAsList() }

    suspend fun selectById(id: String): DeviceBackupAsset? =
        databaseManager.readValue("deviceBackup.selectById") { assets.selectById(id).executeAsOneOrNull() }

    suspend fun selectAllIdsExcept(state: Long): List<String> =
        databaseManager.readValue("deviceBackup.selectAllIds") { assets.selectAllIdsExcept(state).executeAsList() }

    suspend fun selectDue(state: Long, now: Long, maxVideoBytes: Long?, limit: Long, newestFirst: Boolean): List<DeviceBackupAsset> =
        databaseManager.readValue("deviceBackup.selectDue") {
            val videos = maxVideoBytes.orNoVideos()
            if (newestFirst) {
                assets.selectDueNewestFirst(state, now, videos, limit).executeAsList()
            } else {
                assets.selectDueOldestFirst(state, now, videos, limit).executeAsList()
            }
        }

    suspend fun anyPhotoDue(states: Collection<Long>, now: Long): Boolean =
        databaseManager.readValue("deviceBackup.anyPhotoDue") { assets.anyPhotoDue(states, now).executeAsOne() }

    suspend fun anyWithVideosUpTo(states: Collection<Long>, maxVideoBytes: Long?): Boolean =
        databaseManager.readValue("deviceBackup.anyWithVideosUpTo") { assets.anyWithVideosUpTo(states, maxVideoBytes.orNoVideos()).executeAsOne() }

    private fun Long?.orNoVideos(): Long = this ?: -1L

    suspend fun selectByUnique(uniqueId: String): List<DeviceBackupAsset> =
        databaseManager.readValue("deviceBackup.selectByUnique") { assets.selectByUnique(uniqueId).executeAsList() }

    suspend fun selectInStates(states: Collection<Long>): List<DeviceBackupAsset> =
        databaseManager.readValue("deviceBackup.selectInStates") { assets.selectInStates(states).executeAsList() }

    suspend fun statusByState(): List<StatusByState> =
        databaseManager.readValue("deviceBackup.statusByState") { assets.statusByState().executeAsList() }

    suspend fun countInStates(states: List<Long>): Long =
        databaseManager.readValue("deviceBackup.countInStates") { assets.countInStates(states).executeAsOne() }

    suspend fun countSending(states: List<Long>, retrying: String): Long =
        databaseManager.readValue("deviceBackup.countSending") { assets.countSending(states, retrying).executeAsOne() }

    suspend fun selectFailures(state: Long, limit: Long): List<SelectFailures> =
        databaseManager.readValue("deviceBackup.selectFailures") { assets.selectFailures(state, limit).executeAsList() }

    suspend fun markHashed(id: String, contentHash: String, uniqueId: String, state: Long, size: Long) {
        databaseManager.withWriteValue { assets.markHashed(contentHash, uniqueId, state, size, id) }
    }

    suspend fun clearBackoffForReason(reason: String) {
        databaseManager.withWriteValue { assets.clearBackoffForReason(reason) }
    }

    suspend fun setState(id: String, state: Long, lastError: String?, attempts: Long, nextAttemptAt: Long) {
        databaseManager.withWriteValue { assets.setState(state, lastError, attempts, nextAttemptAt, id) }
    }

    suspend fun setStateOfUnique(
        uniqueId: String,
        fromStates: Collection<Long>,
        state: Long,
        lastError: String?,
        nextAttemptAt: Long,
        addAttempts: Long,
    ) {
        databaseManager.withWriteValue { assets.setStateOfUnique(state, lastError, nextAttemptAt, addAttempts, uniqueId, fromStates) }
    }

    suspend fun setUploadTask(uniqueId: String, state: Long, uploadTaskId: Long?) {
        databaseManager.withWriteValue { assets.setUploadTask(state, uploadTaskId, uniqueId) }
    }

    /** Rows whose lastError is in [keep] stay failed. */
    suspend fun requeueFailed(failedState: Long, newState: Long, hashedState: Long, keep: Collection<String>) {
        databaseManager.withWriteValue { assets.requeueFailed(newState, hashedState, failedState, keep) }
    }

    suspend fun requeueFailedByErrorPrefix(failedState: Long, newState: Long, hashedState: Long, prefix: String): Long =
        databaseManager.withWriteValue { assets.requeueFailedByErrorPrefix(newState, hashedState, failedState, prefix).value }

    suspend fun recheckDone(doneState: Long, newState: Long, hashedState: Long) {
        databaseManager.withWriteValue { assets.recheckDone(newState, hashedState, doneState) }
    }

    suspend fun prepareStarts(uniqueId: String): Long =
        databaseManager.readValue("deviceBackup.prepareStarts") { assets.prepareStarts(uniqueId).executeAsOneOrNull() ?: 0 }

    suspend fun countPrepareStart(uniqueId: String) {
        databaseManager.withWriteValue { assets.countPrepareStart(uniqueId) }
    }

    suspend fun clearAllPrepareStarts() {
        databaseManager.withWriteValue { assets.clearAllPrepareStarts() }
    }

    suspend fun clearPrepareStart(uniqueId: String) {
        databaseManager.withWriteValue { assets.clearPrepareStart(uniqueId) }
    }

    suspend fun markLocationWithheld(uniqueId: String) {
        databaseManager.withWriteValue { assets.markLocationWithheld(uniqueId) }
    }

    suspend fun hasLocationsWithheld(): Boolean =
        databaseManager.readValue("deviceBackup.hasLocationsWithheld") { assets.hasLocationsWithheld().executeAsOne() }

    suspend fun locationsWithheld(doneState: Long, limit: Long): List<SelectLocationsWithheld> =
        databaseManager.readValue("deviceBackup.locationsWithheld") { assets.selectLocationsWithheld(doneState, limit).executeAsList() }

    suspend fun settleLocationsWithheld(maxTries: Long, settledStates: Collection<Long>) {
        databaseManager.withWriteValue { assets.settleLocationsWithheld(maxTries, settledStates) }
    }

    suspend fun requeueLocationWithheld(uniqueId: String) {
        databaseManager.withWriteValue { assets.requeueLocationWithheld(uniqueId) }
    }

    suspend fun deferLocationWithheld(uniqueId: String) {
        databaseManager.withWriteValue { assets.deferLocationWithheld(uniqueId) }
    }

    suspend fun clearLocationWithheld(uniqueId: String) {
        databaseManager.withWriteValue { assets.clearLocationWithheld(uniqueId) }
    }

    suspend fun deleteAll() {
        databaseManager.withWriteTransaction {
            assets.deleteAll()
            assets.clearAllPrepareStarts()
            assets.clearAllLocationsWithheld()
            checkpoints.deleteAll()
        }
    }

    suspend fun checkpoints(): Map<String, String> =
        databaseManager.readValue("deviceBackup.checkpoints") {
            checkpoints.selectAll().executeAsList().associate { it.checkpointKey to it.checkpointValue }
        }

    suspend fun saveCheckpoints(values: Map<String, String>) {
        databaseManager.withWriteTransaction { values.forEach { (key, value) -> checkpoints.upsert(key, value) } }
    }

    /** One statement, so a write between the compare and the set can't be lost. */
    suspend fun replaceCheckpointIfEqual(key: String, expected: String, newValue: String) {
        databaseManager.withWriteTransaction { checkpoints.replaceIfEqual(newValue = newValue, key = key, expected = expected) }
    }
}

package id.homebase.api.sync.database

import app.cash.sqldelight.db.SqlDriver

/**
 * Factory for creating test databases with all necessary adapters pre-configured. Centralizes
 * adapter definitions to avoid duplication across test files.
 */
object TestDatabaseFactory {

    // Shared adapters - defined once here and reused across all tests
    private val driveTagIndexAdapter = DriveTagIndex.Adapter(
        identityIdAdapter = UuidAdapter,
        driveIdAdapter = UuidAdapter,
        fileIdAdapter = UuidAdapter,
        tagIdAdapter = UuidAdapter
    )

    private val driveLocalTagIndexAdapter = DriveLocalTagIndex.Adapter(
        identityIdAdapter = UuidAdapter,
        driveIdAdapter = UuidAdapter,
        fileIdAdapter = UuidAdapter,
        tagIdAdapter = UuidAdapter
    )

    private val driveMainIndexAdapter = DriveMainIndex.Adapter(
        identityIdAdapter = UuidAdapter,
        driveIdAdapter = UuidAdapter,
        fileIdAdapter = UuidAdapter,
        globalTransitIdAdapter = UuidAdapter,
        groupIdAdapter = UuidAdapter,
        uniqueIdAdapter = UuidAdapter
    )

    private val keyValueAdapter = KeyValue.Adapter(keyAdapter = UuidAdapter)

    private val outboxAdapter = Outbox.Adapter(
        driveIdAdapter = UuidAdapter,
        uniqueIdAdapter = UuidAdapter,
        dependencyUniqueIdAdapter = UuidAdapter
    )

    private val appNotificationsAdapter = AppNotifications.Adapter(
        identityIdAdapter = UuidAdapter, notificationIdAdapter = UuidAdapter
    )

    private val chatMentionIndexAdapter = ChatMentionIndex.Adapter(
        identityIdAdapter = UuidAdapter,
        driveIdAdapter = UuidAdapter,
        uniqueIdAdapter = UuidAdapter,
        groupIdAdapter = UuidAdapter
    )

    private val chatReadCountAdapter = ChatReadCount.Adapter(groupIdAdapter = UuidAdapter)

    private val connectionCacheAdapter = ConnectionCache.Adapter(identityIdAdapter = UuidAdapter)

    private val contactKeyAdapter = ContactKey.Adapter(identityIdAdapter = UuidAdapter)

    private val contactKeySetAdapter = ContactKeySet.Adapter(identityIdAdapter = UuidAdapter, fileVersionTagAdapter = UuidAdapter)

    private val locationPointAdapter = LocationPoint.Adapter(flushedFileUidAdapter = UuidAdapter)

    /**
     * Creates a test database with all adapters pre-configured. Uses the platform-specific
     * in-memory driver.
     *
     * @param driver Optional custom SQL driver. If null, uses in-memory database.
     * @return Configured OdinDatabase instance ready for testing
     */
    fun createTestDatabase(driver: SqlDriver? = null): OdinDatabase {
        val sqlDriver = driver ?: createInMemoryDatabase()

        return OdinDatabase.Companion(
            sqlDriver,
            appNotificationsAdapter,
            chatMentionIndexAdapter,
            chatReadCountAdapter,
            connectionCacheAdapter,
            contactKeyAdapter,
            contactKeySetAdapter,
            driveLocalTagIndexAdapter,
            driveMainIndexAdapter,
            driveTagIndexAdapter,
            keyValueAdapter,
            locationPointAdapter,
            outboxAdapter
        )
    }
}

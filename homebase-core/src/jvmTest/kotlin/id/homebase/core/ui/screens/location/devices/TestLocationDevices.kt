package id.homebase.core.ui.screens.location.devices

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.api.youauth.AppDrives
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.location.tracking.LocationDeviceId
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher

internal fun TestScope.locationDb(): DatabaseManager {
    val dispatcher = UnconfinedTestDispatcher(testScheduler)
    return DatabaseManager({ newInMemoryJdbcDriver() }, dispatcher = dispatcher, readDispatcher = dispatcher)
}

/** Signed out, so it finds no device. */
internal fun TestScope.locationDevices(db: DatabaseManager): LocationDeviceDirectory {
    val uploader = object : OutboxUploader {
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {}
    }
    return LocationDeviceDirectory(db, CredentialsManager(), LocationDeviceId(), AppDrives(), OutboxSync(db, uploader, EventBus(), backgroundScope))
}

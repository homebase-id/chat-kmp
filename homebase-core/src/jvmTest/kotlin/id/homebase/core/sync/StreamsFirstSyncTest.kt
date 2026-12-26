package id.homebase.core.sync

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.FirstSync
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.chat.services.sticker.StickerStream
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.ui.screens.email.EmailStream
import id.homebase.core.ui.screens.vault.VaultStream
import id.homebase.core.ui.screens.webdrop.WebDropStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamsFirstSyncTest {
    @Test
    fun eachStreamHearsTheEndOnlyOnceItReadTheDriveAgain() = runTest {
        val db = DatabaseManager({ newInMemoryJdbcDriver() })
        val firstSync = MutableStateFlow<FirstSync>(FirstSync.Running)
        val bus = EventBus()
        val credentials = CredentialsManager()
        val email = EmailStream(db, credentials, bus, backgroundScope, firstSync)
        val vault = VaultStream(db, credentials, bus, backgroundScope, firstSync)
        val webDrop = WebDropStream(db, credentials, bus, backgroundScope, firstSync)
        val stickers = StickerStream(db, credentials, bus, backgroundScope, firstSync)
        val streams = listOf(email.firstSync to email.isLoaded, vault.firstSync to vault.isLoaded, webDrop.firstSync to webDrop.isLoaded, stickers.firstSync to stickers.isLoaded)
        runCurrent()
        assertEquals(List(4) { FirstSync.Running to false }, streams.map { (sync, loaded) -> sync.value to loaded.value })

        firstSync.value = FirstSync.Ended
        runCurrent()
        assertEquals(List(4) { FirstSync.Ended to true }, streams.map { (sync, loaded) -> sync.value to loaded.value })
        db.close()
    }
}

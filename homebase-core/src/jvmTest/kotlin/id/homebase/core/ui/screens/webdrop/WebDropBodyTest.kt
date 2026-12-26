package id.homebase.core.ui.screens.webdrop

import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
import id.homebase.core.ui.screens.webdrop.model.DropRow
import id.homebase.core.ui.screens.webdrop.model.DropStatus
import id.homebase.core.webdrop.WebDropReceiptContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class WebDropBodyTest {
    private fun body(firstSync: FirstSync, drops: List<DropRow> = emptyList()) = webDropBody(WebDropUiState(drops = drops, isLoaded = true, firstSync = firstSync))

    @Test
    fun withNoDropsItLoadsFailsOrIsEmptyAsTheFirstSyncSays() {
        assertEquals(WebDropBody.Loading, body(FirstSync.Running))
        assertEquals(WebDropBody.LoadFailed, body(FirstSync.Failed(FailureKind.Server)))
        assertEquals(WebDropBody.Empty, body(FirstSync.Ended))
        assertEquals(WebDropBody.Loading, webDropBody(WebDropUiState()))
    }

    @Test
    fun theDropsHereShowWhateverTheSyncDoes() {
        val receipt = WebDropReceiptContent(name = "a.jpg", files = emptyList(), url = "https://frodo.example.com/drop/1", ttl = 3600, createdAt = 0)
        val drop = DropRow(Uuid.random(), Uuid.random(), null, receipt, DropStatus.Removed)
        assertEquals(WebDropBody.Drops, body(FirstSync.Running, listOf(drop)))
        assertEquals(WebDropBody.Drops, body(FirstSync.Failed(FailureKind.Server), listOf(drop)))
    }
}

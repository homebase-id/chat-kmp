package id.homebase.core.share

import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class WarmShareTest {

    private fun file(name: String) = PickedDropFile("/staged/$name", name, "image/jpeg", size = 0)

    @Test
    fun aLiveScreenSeesASecondShareWithTheNewFiles() = runBlocking<Unit> {
        val state = WebDropShareFlowState(ShareContentProcessor(ShareCacheStorage()))
        state.setDraft(listOf(file("first.jpg")))
        assertEquals("first.jpg", state.pending.filterNotNull().first().files.single().name)
        state.consume()

        state.setDraft(listOf(file("second.jpg")))

        assertEquals("second.jpg", state.pending.filterNotNull().first().files.single().name)
    }

    @Test
    fun aSecondShareReplacesAnUnconsumedFirst() = runBlocking<Unit> {
        val state = WebDropShareFlowState(ShareContentProcessor(ShareCacheStorage()))
        state.setDraft(listOf(file("first.jpg")))
        state.setDraft(listOf(file("second.jpg")))
        assertEquals("second.jpg", state.consume()?.files?.single()?.name)
    }
}

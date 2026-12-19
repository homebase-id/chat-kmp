package id.homebase.core.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ScreenViewersTest {
    @Test
    fun aScreenIsOpenWhileAnyOfItsViewersIsComposedAndClosedOnceTheLastLeaves() = runComposeUiTest {
        val viewers = ScreenViewers()
        val held = mutableStateOf(0)
        val window = mutableStateOf(false)
        setContent {
            CompositionLocalProvider(LocalScreenViewers provides viewers) {
                repeat(held.value) { ViewerPresence.Hold() }
                if (window.value) ViewerPresence.TakeWindow()
            }
        }
        waitForIdle()
        assertEquals(false, viewers.open)

        held.value = 2
        waitForIdle()
        assertEquals(true, viewers.open, "a viewer's pages hold it")
        held.value = 1
        waitForIdle()
        assertEquals(true, viewers.open, "one page leaving keeps it")
        held.value = 0
        waitForIdle()
        assertEquals(false, viewers.open)

        window.value = true
        waitForIdle()
        assertEquals(true, viewers.open, "a host's TakeWindow alone, as Feed's file preview")
        assertEquals(false, ViewerPresence.open.value, "without Hold's inset hand-over")
        window.value = false
        waitForIdle()
        assertEquals(false, viewers.open)
    }
}

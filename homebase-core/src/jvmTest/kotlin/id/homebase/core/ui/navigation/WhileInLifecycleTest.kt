package id.homebase.core.ui.navigation

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class WhileInLifecycleTest {
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun followingVisibilityALossOfFocusChangesNothingAndHidingLeaves() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val owner = Owner()
        val events = mutableListOf<String>()
        val job = launch(Dispatchers.Main) {
            owner.whileIn(Lifecycle.State.STARTED, { events += "visible" }, { events += "hidden" })
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(listOf("visible"), events)

        // A dialog, Control Center or Face ID: focus is lost, the app stays visible.
        owner.registry.currentState = Lifecycle.State.STARTED
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(listOf("visible"), events)

        owner.registry.currentState = Lifecycle.State.CREATED
        assertEquals(listOf("visible", "hidden"), events)
        job.cancel()
    }

    @Test
    fun followingFocusALossOfFocusLeaves() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val owner = Owner()
        val events = mutableListOf<String>()
        val job = launch(Dispatchers.Main) {
            owner.whileIn(Lifecycle.State.RESUMED, { events += "resumed" }, { events += "paused" })
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        owner.registry.currentState = Lifecycle.State.STARTED
        assertEquals(listOf("resumed", "paused"), events)
        job.cancel()
    }
}

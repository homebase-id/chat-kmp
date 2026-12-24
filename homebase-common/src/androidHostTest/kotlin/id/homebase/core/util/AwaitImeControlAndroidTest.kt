package id.homebase.core.util

import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowInsetsController.OnControllableInsetsChangedListener
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AwaitImeControlAndroidTest {

    private class FakeController(var controllable: Int) {
        val listeners = mutableListOf<OnControllableInsetsChangedListener>()
        val controller: WindowInsetsController = Proxy.newProxyInstance(
            WindowInsetsController::class.java.classLoader,
            arrayOf(WindowInsetsController::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "addOnControllableInsetsChangedListener" -> {
                    val listener = args[0] as OnControllableInsetsChangedListener
                    listeners += listener
                    listener.onControllableInsetsChanged(proxy as WindowInsetsController, controllable)
                }
                "removeOnControllableInsetsChangedListener" -> listeners -= args[0] as OnControllableInsetsChangedListener
                else -> error("unexpected ${method.name}")
            }
            null
        } as WindowInsetsController

        fun change(types: Int) {
            controllable = types
            listeners.toList().forEach { it.onControllableInsetsChanged(controller, types) }
        }
    }

    @Test
    fun waitsUntilTheWindowControlsTheKeyboard() = runTest {
        val fake = FakeController(controllable = WindowInsets.Type.systemBars())
        val wait = async(start = CoroutineStart.UNDISPATCHED) { fake.controller.awaitImeControl() }
        assertFalse(wait.isCompleted)

        fake.change(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
        wait.await()
        assertTrue(fake.listeners.isEmpty())
    }

    @Test
    fun returnsAtOnceWhenTheWindowAlreadyControlsTheKeyboard() = runTest {
        val fake = FakeController(controllable = WindowInsets.Type.ime())
        fake.controller.awaitImeControl()
        assertTrue(fake.listeners.isEmpty())
    }

    @Test
    fun cancellingStopsListening() = runTest {
        val fake = FakeController(controllable = 0)
        val wait = async(start = CoroutineStart.UNDISPATCHED) { fake.controller.awaitImeControl() }
        wait.cancel()
        assertTrue(fake.listeners.isEmpty())
    }
}

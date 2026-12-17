package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.FailureKind
import id.homebase.chat.miniapp.MiniAppGateState
import id.homebase.chat.miniapp.MiniAppHookRun
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class FollowDriveGateTest {
    private val state = MutableStateFlow(MiniAppGateState())
    private var loads = 0
    private var hookRuns = 0

    @Test
    fun offlineInstalledLoadsTheFolderWithoutSharingOrPurge() = runTest {
        val follow = launch { followDriveGate(state, { loads++ }, { hookRuns++ }) }
        runCurrent()
        assertEquals(0, loads, "nothing while checking")

        state.value = MiniAppGateState(installed = true, checkFailure = FailureKind.Other)
        runCurrent()

        assertEquals(1, loads)
        assertEquals(0, hookRuns)
        follow.cancel()
    }

    @Test
    fun eachHookRunLoadsAgainAndStartsSharing() = runTest {
        val follow = launch { followDriveGate(state, { loads++ }, { hookRuns++ }) }
        state.value = MiniAppGateState(installed = true)
        runCurrent()
        state.value = MiniAppGateState(installed = true, granted = true, hookRun = MiniAppHookRun("t", 1))
        runCurrent()
        state.value = MiniAppGateState(installed = true, granted = true, hookRun = MiniAppHookRun("t", 2))
        runCurrent()

        assertEquals(3, loads)
        assertEquals(2, hookRuns)
        follow.cancel()
    }

    @Test
    fun aNewSignInInstalledLoadsAgain() = runTest {
        val follow = launch { followDriveGate(state, { loads++ }, { hookRuns++ }) }
        state.value = MiniAppGateState(installed = true)
        runCurrent()
        state.value = MiniAppGateState()
        runCurrent()
        state.value = MiniAppGateState(installed = true)
        runCurrent()

        assertEquals(2, loads)
        follow.cancel()
    }
}

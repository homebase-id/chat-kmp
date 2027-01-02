package id.homebase.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class WebSocketHoldPolicyTest {
    @Test
    fun theSocketIsOpenForSomeoneSignedInWhoIsInFrontOrHoldsIt() {
        fun open(held: Boolean = false, headless: Boolean = false, foreground: Boolean = true, push: Boolean = true) =
            shouldSocketBeOpen(signedIn = true, held, headless, foreground, backgroundSyncViaPush = push)

        assertEquals(true, open(), "in front")
        assertEquals(false, open(foreground = false), "in the background, push covers it")
        assertEquals(true, open(foreground = false, push = false), "in the background without push")
        assertEquals(true, open(foreground = false, held = true), "a call in the background")
        // A process starts out as in the foreground, whoever woke it.
        assertEquals(false, open(headless = true), "a process nobody opened")
        assertEquals(true, open(headless = true, held = true), "a call in a process nobody opened")
    }

    @Test
    fun theSocketIsNeverOpenWhenSignedOut() {
        val both = listOf(true, false)
        for (held in both) for (headless in both) for (foreground in both) for (push in both) {
            assertFalse(shouldSocketBeOpen(signedIn = false, held, headless, foreground, push), "held=$held headless=$headless foreground=$foreground push=$push")
        }
    }

    @Test
    fun parkingTheWsMarksTheConnectionOffline() {
        // OdinWebSocketClient.close() never fires onDisconnected: if the park didn't flip the state itself,
        // isOnline (= connectionState.isConnected) would stay true and BackgroundSyncOrchestrator
        // would skip the FCM→HTTP background sync ("WS online — skipping").
        val connected = AuthConnectionState(isConnecting = false, isConnected = true)
        val parked = connectionStateAfterWsPark(connected)
        assertFalse(parked.isConnected, "a parked WS must report disconnected so background HTTP sync runs")
        assertFalse(parked.isConnecting, "a parked WS is not mid-connect")
    }
}

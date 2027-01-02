package id.homebase.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Locks the #1108 background-WS policy: suppress the notify WS only when backgrounded on a
 * push-capable platform (Android/iOS). Foreground always keeps it; a platform with no push fallback
 * (Desktop/Web) always keeps it. Also covers the `wsHoldDecision` control flow and — the bug this
 * change nearly shipped — that parking the WS marks the connection offline (so the FCM→HTTP
 * background sync engages instead of being skipped as "WS online").
 */
class WebSocketHoldPolicyTest {

    @Test
    fun foregroundAlwaysKeepsTheWs() {
        assertTrue(shouldKeepWebSocketConnected(foreground = true, backgroundSyncViaPush = true))
        assertTrue(shouldKeepWebSocketConnected(foreground = true, backgroundSyncViaPush = false))
    }

    @Test
    fun backgroundedOnPushCapablePlatformSuppressesTheWs() {
        // The one case that changes: Android/iOS in the background rely on FCM/APNs + HTTP.
        assertFalse(shouldKeepWebSocketConnected(foreground = false, backgroundSyncViaPush = true))
    }

    @Test
    fun backgroundedWithoutPushFallbackKeepsTheWs() {
        // Desktop/Web have no push path, so the WS must stay up even when the window loses focus.
        assertTrue(shouldKeepWebSocketConnected(foreground = false, backgroundSyncViaPush = false))
    }

    /* ---- wsHoldDecision control flow ---- */

    @Test
    fun backgroundedOnPushPlatformWithLiveWsParks() {
        // The core #1108 behavior: an already-connected WS is closed when we go background.
        assertEquals(
            WsHoldAction.CLOSE,
            wsHoldDecision(foreground = false, backgroundSyncViaPush = true, wsPresent = true, authResolved = true),
        )
    }

    @Test
    fun foregroundingWithNoWsReconnectsOnceAuthResolved() {
        assertEquals(
            WsHoldAction.CONNECT,
            wsHoldDecision(foreground = true, backgroundSyncViaPush = true, wsPresent = false, authResolved = true),
        )
    }

    @Test
    fun headlessProcessWithCallHoldConnectsTheWs() {
        val authResolved = wsAuthResolved(drivesResolved = true, headless = true, held = true)
        assertEquals(
            WsHoldAction.CONNECT,
            wsHoldDecision(foreground = false, backgroundSyncViaPush = true, wsPresent = false, authResolved = authResolved, held = true),
        )
    }

    @Test
    fun headlessProcessWithoutHoldStaysUnresolved() {
        assertEquals(false, wsAuthResolved(drivesResolved = true, headless = true, held = false))
        assertEquals(false, wsAuthResolved(drivesResolved = false, headless = true, held = true))
    }

    @Test
    fun doesNotConnectBeforeAuthResolves() {
        // The Authenticated branch asks once the drives are mounted; nothing before it opens one.
        assertEquals(
            WsHoldAction.NONE,
            wsHoldDecision(foreground = true, backgroundSyncViaPush = true, wsPresent = false, authResolved = false),
        )
    }

    @Test
    fun doesNotParkAWsThatIsAlreadyGone() {
        assertEquals(
            WsHoldAction.NONE,
            wsHoldDecision(foreground = false, backgroundSyncViaPush = true, wsPresent = false, authResolved = true),
        )
    }

    @Test
    fun desktopBackgroundedNeverParksEvenWithLiveWs() {
        // No push fallback → keep the WS; a present client stays (NONE, not CLOSE).
        assertEquals(
            WsHoldAction.NONE,
            wsHoldDecision(foreground = false, backgroundSyncViaPush = false, wsPresent = true, authResolved = true),
        )
    }

    @Test
    fun alreadyConnectedForegroundIsANoOp() {
        assertEquals(
            WsHoldAction.NONE,
            wsHoldDecision(foreground = true, backgroundSyncViaPush = true, wsPresent = true, authResolved = true),
        )
    }

    @Test
    fun signedOutClosesTheWsWhateverHoldsItOpen() {
        for (foreground in listOf(true, false)) for (push in listOf(true, false)) for (held in listOf(true, false)) for (replace in listOf(true, false)) {
            val authResolved = wsAuthResolved(drivesResolved = false, headless = false, held = held)
            val case = "foreground=$foreground push=$push held=$held replace=$replace"
            assertEquals(WsHoldAction.CLOSE, wsHoldDecision(foreground, push, wsPresent = true, authResolved, held, replace), case)
            assertEquals(WsHoldAction.NONE, wsHoldDecision(foreground, push, wsPresent = false, authResolved, held, replace), case)
        }
    }

    @Test
    fun aHeadlessProcessClosesTheWsWithItsLastHold() {
        // The process starts out as in the foreground, whoever woke it.
        val authResolved = wsAuthResolved(drivesResolved = true, headless = true, held = false)
        assertEquals(
            WsHoldAction.CLOSE,
            wsHoldDecision(foreground = true, backgroundSyncViaPush = true, wsPresent = true, authResolved = authResolved),
        )
    }

    @Test
    fun aChangedDriveListReplacesTheWsOnlyWhereItStaysOpen() {
        fun decision(foreground: Boolean, wsPresent: Boolean) =
            wsHoldDecision(foreground, backgroundSyncViaPush = true, wsPresent = wsPresent, authResolved = true, replace = true)
        assertEquals(WsHoldAction.REPLACE, decision(foreground = true, wsPresent = true))
        assertEquals(WsHoldAction.CONNECT, decision(foreground = true, wsPresent = false))
        assertEquals(WsHoldAction.CLOSE, decision(foreground = false, wsPresent = true))
        assertEquals(WsHoldAction.NONE, decision(foreground = false, wsPresent = false))
    }

    /* ---- the bug: parking must mark us offline ---- */

    @Test
    fun parkingTheWsMarksTheConnectionOffline() {
        // Regression guard for the bug found during implementation: OdinWebSocketClient.close() never
        // fires onDisconnected, so openOrCloseSocket must flip the state offline itself. If it didn't,
        // isOnline (= connectionState.isConnected) would stay true and BackgroundSyncOrchestrator
        // would skip the FCM→HTTP background sync ("WS online — skipping").
        val connected = AuthConnectionState(isConnecting = false, isConnected = true)
        val parked = connectionStateAfterWsPark(connected)
        assertFalse(parked.isConnected, "a parked WS must report disconnected so background HTTP sync runs")
        assertFalse(parked.isConnecting, "a parked WS is not mid-connect")
    }

    @Test
    fun aHoldKeepsTheWsWhileBackgroundedOnPushPlatform() {
        assertTrue(shouldKeepWebSocketConnected(foreground = false, backgroundSyncViaPush = true, held = true))
        assertEquals(
            WsHoldAction.NONE,
            wsHoldDecision(foreground = false, backgroundSyncViaPush = true, wsPresent = true, authResolved = true, held = true),
        )
        assertEquals(
            WsHoldAction.CONNECT,
            wsHoldDecision(foreground = false, backgroundSyncViaPush = true, wsPresent = false, authResolved = true, held = true),
        )
    }

    @Test
    fun releasingTheLastHoldWhileBackgroundedParksTheWs() {
        assertEquals(
            WsHoldAction.CLOSE,
            wsHoldDecision(foreground = false, backgroundSyncViaPush = true, wsPresent = true, authResolved = true, held = false),
        )
    }
}

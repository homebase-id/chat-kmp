package id.homebase.core.notifications

import id.homebase.api.common.OdinId
import id.homebase.api.youauth.YouAuthState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A Community tap opens our own web app, never the sender's domain, and is not dropped on a cold start. */
class CommunityTapTest {

    private val ownDomain = "frodo.dotyou.cloud"

    private val authenticated =
        YouAuthState.Authenticated(
            identity = OdinId(ownDomain),
            clientAuthToken = "tok",
            sharedSecret = "sec",
        )

    // region buildCommunityTapEvent — pure URL mapping

    @Test
    fun community_opensOwnIdentityRedirect() {
        val event = buildCommunityTapEvent(
            ownDomain = ownDomain,
            typeId = "channel-1",
            tagId = "msg-9",
        )
        assertEquals(
            NotificationNavigationEvent.OpenUrl(
                "https://frodo.dotyou.cloud/apps/community/redirect/channel-1/msg-9"
            ),
            event,
        )
    }

    @Test
    fun nullDomain_whenLoggedOut_returnsNull() {
        // No active credentials → nothing to open; must not fabricate a URL.
        assertNull(buildCommunityTapEvent(null, "a", "b"))
    }

    @Test
    fun blankDomain_returnsNull() {
        // Guards the isBlank() half of the isNullOrBlank() check: an empty domain
        // must not produce "https:///apps/community/...".
        assertNull(buildCommunityTapEvent("", "a", "b"))
    }

    // endregion

    // region resolveCommunityTapEvent — awaits credential restoration (cold-start race)

    @Test
    fun resolve_whenAlreadyAuthenticated_returnsUrl() = runTest {
        val authState = MutableStateFlow<YouAuthState>(authenticated)

        val event = resolveCommunityTapEvent(
            authState = authState,
            typeId = "channel-1",
            tagId = "msg-9",
            timeout = 2.seconds,
        )

        assertEquals(
            NotificationNavigationEvent.OpenUrl(
                "https://frodo.dotyou.cloud/apps/community/redirect/channel-1/msg-9"
            ),
            event,
        )
    }

    @Test
    fun resolve_awaitsRestoration_thenReturnsUrl() = runTest {
        // Cold start: authState is still Initializing at tap time, then flips to
        // Authenticated ~12 ms later as restoreSession() completes.
        val authState = MutableStateFlow<YouAuthState>(YouAuthState.Initializing)

        val job = launch {
            val event = resolveCommunityTapEvent(
                authState = authState,
                typeId = "c",
                tagId = "m",
                timeout = 2.seconds,
            )
            assertEquals(
                NotificationNavigationEvent.OpenUrl(
                    "https://frodo.dotyou.cloud/apps/community/redirect/c/m"
                ),
                event,
            )
        }

        launch {
            delay(12.milliseconds)
            authState.value = authenticated
        }

        job.join()
    }

    @Test
    fun resolve_timesOut_whenStuckInitializing_returnsNull() = runTest {
        // Wedged restoration — credentials never arrive within the budget. The tap
        // produces no navigation rather than hanging.
        val authState = MutableStateFlow<YouAuthState>(YouAuthState.Initializing)

        assertNull(
            resolveCommunityTapEvent(authState, "c", "m", 2.seconds)
        )
    }

    @Test
    fun resolve_whenUnauthenticated_returnsNull() = runTest {
        // Logged-out tap of a stale notification resolves immediately to null.
        val authState = MutableStateFlow<YouAuthState>(YouAuthState.Unauthenticated)

        assertNull(
            resolveCommunityTapEvent(authState, "c", "m", 2.seconds)
        )
    }

    // endregion
}

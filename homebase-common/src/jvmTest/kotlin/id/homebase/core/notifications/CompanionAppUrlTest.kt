package id.homebase.core.notifications

import id.homebase.api.common.OdinId
import id.homebase.api.youauth.YouAuthState
import id.homebase.core.config.AppConfig
import id.homebase.core.config.COMMUNITY_APP_ID
import id.homebase.core.config.FEED_APP_ID
import id.homebase.core.config.MAIL_APP_ID
import id.homebase.core.config.OWNER_APP_ID
import id.homebase.core.config.OWNER_CONNECTION_ACCEPTED_TYPE_ID
import id.homebase.core.config.OWNER_CONNECTION_REQUEST_TYPE_ID
import id.homebase.core.config.OWNER_FOLLOWER_TYPE_ID
import id.homebase.core.config.OWNER_RISK_REPORT_GENERATED_TYPE_ID
import id.homebase.core.config.OWNER_SHARD_REQUESTED_TYPE_ID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Pins the redirect URL a tapped notification builds for the web-app companions
 * (community, owner, mail). These open the *logged-in* identity's own web
 * app — NOT the message sender's domain. The companion web clients are served
 * from and authenticated against our own identity; the author's host has no
 * session for us. Mirrors the RN app (which built these from getIdentity()).
 *
 * Regression guards:
 *  - the original KMP port used notification.senderId here, sending the user to
 *    a stranger's domain on tap;
 *  - reading the domain synchronously dropped the tap on cold start, before
 *    restoreSession() had populated credentials — [resolveCompanionAppUrlEvent]
 *    awaits auth restoration (reusing awaitAuthRestored) to close that race.
 */
class CompanionAppUrlTest {

    private val ownDomain = "frodo.dotyou.cloud"

    private val authenticated =
        YouAuthState.Authenticated(
            identity = OdinId(ownDomain),
            clientAuthToken = "tok",
            sharedSecret = "sec",
        )

    // region buildCompanionAppUrlEvent — pure URL mapping

    @Test
    fun community_opensOwnIdentityRedirect() {
        val event = buildCompanionAppUrlEvent(
            appId = COMMUNITY_APP_ID,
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
    fun owner_opensOwnConnections() {
        val event = buildCompanionAppUrlEvent(OWNER_APP_ID, ownDomain, "x", "y")
        assertEquals(
            NotificationNavigationEvent.OpenUrl("https://frodo.dotyou.cloud/owner/connections"),
            event,
        )
    }

    @Test
    fun mail_opensOwnInbox() {
        val event = buildCompanionAppUrlEvent(MAIL_APP_ID, ownDomain, "thread-1", "")
        assertEquals(
            NotificationNavigationEvent.OpenUrl(
                "https://frodo.dotyou.cloud/apps/mail/inbox/thread-1"
            ),
            event,
        )
    }

    @Test
    fun feed_isNotACompanion() {
        // The web feed app has no /apps/feed/post/{id} route: that URL 404'd in a Custom Tab.
        assertNull(buildCompanionAppUrlEvent(FEED_APP_ID, ownDomain, "", "post-7"))
    }

    @Test
    fun nullDomain_whenLoggedOut_returnsNull() {
        // No active credentials → nothing to open; must not fabricate a URL.
        assertNull(buildCompanionAppUrlEvent(COMMUNITY_APP_ID, null, "a", "b"))
    }

    @Test
    fun blankDomain_returnsNull() {
        // Guards the isBlank() half of the isNullOrBlank() check: an empty domain
        // must not produce "https:///apps/community/...".
        assertNull(buildCompanionAppUrlEvent(COMMUNITY_APP_ID, "", "a", "b"))
    }

    @Test
    fun unknownApp_returnsNull() {
        // Chat (and anything else) navigates in-app, not via this helper.
        assertNull(buildCompanionAppUrlEvent(AppConfig.APP_ID, ownDomain, "a", "b"))
    }

    // endregion

    // region resolveCompanionAppUrlEvent — awaits credential restoration (cold-start race)

    @Test
    fun resolve_whenAlreadyAuthenticated_returnsUrl() = runTest {
        val authState = MutableStateFlow<YouAuthState>(authenticated)

        val event = resolveCompanionAppUrlEvent(
            appId = COMMUNITY_APP_ID,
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
            val event = resolveCompanionAppUrlEvent(
                appId = COMMUNITY_APP_ID,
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
            resolveCompanionAppUrlEvent(COMMUNITY_APP_ID, authState, "c", "m", 2.seconds)
        )
    }

    @Test
    fun resolve_whenUnauthenticated_returnsNull() = runTest {
        // Logged-out tap of a stale notification resolves immediately to null.
        val authState = MutableStateFlow<YouAuthState>(YouAuthState.Unauthenticated)

        assertNull(
            resolveCompanionAppUrlEvent(COMMUNITY_APP_ID, authState, "c", "m", 2.seconds)
        )
    }

    // endregion

    // region buildSecurityTapEvent — opens Settings > Security in-app

    @Test
    fun riskReport_opensTheSecurityPage() =
        assertEquals(NotificationNavigationEvent.OpenSecurity(helpOthers = false), buildSecurityTapEvent(OWNER_APP_ID, OWNER_RISK_REPORT_GENERATED_TYPE_ID))

    @Test
    fun recoveryRequest_opensHelpOthersRecover() =
        assertEquals(NotificationNavigationEvent.OpenSecurity(helpOthers = true), buildSecurityTapEvent(OWNER_APP_ID, OWNER_SHARD_REQUESTED_TYPE_ID))

    @Test
    fun anyOtherNotification_isNotASecurityTap() {
        assertNull(buildSecurityTapEvent(OWNER_APP_ID, OWNER_FOLLOWER_TYPE_ID))
        assertNull(buildSecurityTapEvent(AppConfig.APP_ID, OWNER_SHARD_REQUESTED_TYPE_ID))
    }

    // endregion

    // region buildConnectionRequestTapEvent — reviewed in-app

    @Test
    fun connectionRequest_opensRequesterContactDetail() {
        // The sender is the identity asking to connect, so their contact detail — where the
        // request is reviewed and accepted — is what opens, NOT the owner web console.
        assertEquals(
            NotificationNavigationEvent.OpenConnectionRequest("sam.dotyou.cloud"),
            buildConnectionRequestTapEvent(
                appId = OWNER_APP_ID,
                typeId = OWNER_CONNECTION_REQUEST_TYPE_ID,
                senderId = "sam.dotyou.cloud",
            ),
        )
    }

    @Test
    fun connectionRequest_normalizesSenderCase() {
        // The contact uniqueId is md5 of the lowercased domain, so the event must carry the
        // lowercased form or the screen keys onto a different (non-existent) contact.
        assertEquals(
            NotificationNavigationEvent.OpenConnectionRequest("sam.dotyou.cloud"),
            buildConnectionRequestTapEvent(
                OWNER_APP_ID, OWNER_CONNECTION_REQUEST_TYPE_ID, " Sam.DotYou.Cloud "
            ),
        )
    }

    @Test
    fun connectionRequest_withoutSender_fallsThroughToCompanionUrl() {
        // No domain means no contact screen to open — the tap must fall through to the owner
        // web console rather than navigating somewhere meaningless.
        assertNull(
            buildConnectionRequestTapEvent(OWNER_APP_ID, OWNER_CONNECTION_REQUEST_TYPE_ID, null)
        )
        assertNull(
            buildConnectionRequestTapEvent(OWNER_APP_ID, OWNER_CONNECTION_REQUEST_TYPE_ID, "  ")
        )
    }

    @Test
    fun otherOwnerNotifications_stillOpenTheWebConsole() {
        // Only the connection-request type is handled in-app; followers, accepted connections
        // and introductions keep going to /owner/connections.
        assertNull(
            buildConnectionRequestTapEvent(OWNER_APP_ID, OWNER_FOLLOWER_TYPE_ID, "sam.dotyou.cloud")
        )
        assertNull(
            buildConnectionRequestTapEvent(
                OWNER_APP_ID, OWNER_CONNECTION_ACCEPTED_TYPE_ID, "sam.dotyou.cloud"
            )
        )
    }

    @Test
    fun nonOwnerApp_withSameTypeId_returnsNull() {
        // typeId alone must not trigger the in-app route — it's only meaningful under the
        // owner appId (chat reuses typeId as the conversation id).
        assertNull(
            buildConnectionRequestTapEvent(
                AppConfig.APP_ID, OWNER_CONNECTION_REQUEST_TYPE_ID, "sam.dotyou.cloud"
            )
        )
    }

    // endregion
}

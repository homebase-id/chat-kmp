package id.homebase.core.notifications

import id.homebase.core.util.isDesktop
import io.ktor.client.HttpClient
import id.homebase.api.youauth.ClientRegistrationApi
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.SecureByteArray
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.isIos
import id.homebase.notifshared.MOMENT_COMMENT_TAG_SENTINEL
import id.homebase.notifshared.isMomentsPush
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.notifications.PushNotificationApi
import id.homebase.api.client.notifications.PushSubscriptionResponse
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.share.NotificationContentLevel
import id.homebase.api.youauth.YouAuthState
import id.homebase.core.config.AppConfig
import id.homebase.core.config.COMMUNITY_APP_ID
import id.homebase.core.config.FEED_APP_ID
import id.homebase.core.config.MAIL_APP_ID
import id.homebase.core.config.OWNER_APP_ID
import id.homebase.core.config.OWNER_CONNECTION_REQUEST_TYPE_ID
import id.homebase.core.config.OWNER_RISK_REPORT_GENERATED_TYPE_ID
import id.homebase.core.config.OWNER_SHARD_REQUESTED_TYPE_ID
import id.homebase.core.localization.TranslationUtil
import id.homebase.resources.MR
import id.homebase.resources.chat_preview_sender_prefix
import id.homebase.core.navigation.ActiveConversation
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.navigation.Route
import id.homebase.core.sync.awaitAuthRestored
import id.homebase.core.util.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

enum class SubscriptionVerificationStatus {
    OK, NOT_REGISTERED, NO_LOCAL_TOKEN, TOKEN_MISMATCH
}

data class SubscriptionVerificationDetail(
    val status: SubscriptionVerificationStatus,
    val serverToken: String? = null,
    val friendlyName: String? = null,
)

/**
 * Builds the browser-redirect navigation event for a tapped notification from a
 * web-app companion (community, owner, mail). These open the *logged-in*
 * identity's own web app — never the message sender's domain: the companion web
 * clients are served from and authenticated against our own identity, and the
 * author's host has no session for us. Faithful to the RN app, which built these
 * from getIdentity().
 *
 * @param ownDomain the active (logged-in) identity's domain, or null when logged
 *   out / credentials not yet ready — in which case there is nothing to open.
 * @return the [NotificationNavigationEvent.OpenUrl] to emit, or null for a null
 *   domain or a non-companion appId (e.g. chat, which navigates in-app).
 */
internal fun buildCompanionAppUrlEvent(
    appId: String,
    ownDomain: String?,
    typeId: String,
    tagId: String,
): NotificationNavigationEvent.OpenUrl? {
    if (ownDomain.isNullOrBlank()) return null
    return when (appId) {
        COMMUNITY_APP_ID ->
            NotificationNavigationEvent.OpenUrl(
                "https://$ownDomain/apps/community/redirect/$typeId/$tagId"
            )

        OWNER_APP_ID -> {
            val path = when (typeId) {
                OWNER_SHARD_REQUESTED_TYPE_ID -> "security/release-shards"
                OWNER_RISK_REPORT_GENERATED_TYPE_ID -> "security/overview"
                else -> "connections"
            }
            NotificationNavigationEvent.OpenUrl("https://$ownDomain/owner/$path")
        }

        MAIL_APP_ID ->
            NotificationNavigationEvent.OpenUrl("https://$ownDomain/apps/mail/inbox/$typeId")

        else -> null
    }
}

/** Apps whose notifications open the logged-in identity's own web app in the browser. */
internal val COMPANION_APP_IDS = setOf(COMMUNITY_APP_ID, OWNER_APP_ID, MAIL_APP_ID)

/**
 * A feed tap opens in-app. [tagId] is the post's globalTransitId (new post, comment) or our own
 * post's fileId (reaction); PostDetail resolves either. The web feed app has no route for a bare
 * id, so the WebView feed opens at its root, as the web's own notification click does.
 */
internal fun buildFeedTapEvent(tagId: String, useNativeFeed: Boolean): NotificationNavigationEvent {
    // The server sends Guid.Empty when a feed file carries no globalTransitId.
    val postId = Uuid.parseOrNull(tagId)?.takeIf { it != Uuid.NIL }
    return if (useNativeFeed && postId != null) {
        NotificationNavigationEvent.OpenFeedPost(postId.toString())
    } else {
        NotificationNavigationEvent.OpenApp(Route.Feed)
    }
}

/**
 * Routes a tapped owner-app connection-request notification to the in-app contact detail for the
 * requester, where it can be reviewed and accepted (with the add-to-circles picker) — instead of
 * the owner web console in the browser, which is where every other owner notification goes via
 * [buildCompanionAppUrlEvent].
 *
 * Unlike the companion URLs, this one is keyed on the *sender*: they're the identity asking to
 * connect, so their contact detail is the thing to open. Their host is never contacted for a
 * session — the screen reads our own pending-request list and their public profile.
 *
 * @return the event to emit, or null when this isn't an owner connection-request tap or the
 *   payload carries no sender — both fall through to the normal companion-URL handling, since
 *   without a domain there is no contact screen to open.
 */
internal fun buildConnectionRequestTapEvent(
    appId: String,
    typeId: String,
    senderId: String?,
): NotificationNavigationEvent.OpenConnectionRequest? {
    if (appId != OWNER_APP_ID || typeId != OWNER_CONNECTION_REQUEST_TYPE_ID) return null
    val sender = senderId?.trim()?.lowercase()?.ifBlank { null } ?: return null
    return NotificationNavigationEvent.OpenConnectionRequest(sender)
}

/**
 * How long a companion-app tap waits for credentials to be restored before
 * giving up. Mirrors BackgroundSyncOrchestrator's AUTH_RESTORE_TIMEOUT: the
 * observed cold-wake restore window is ~12 ms, and 2 s leaves headroom for a
 * slow-disk / contended-Koin-init start without hanging a logged-out tap.
 */
private val COMPANION_AUTH_RESTORE_TIMEOUT = 2.seconds

/**
 * Sender-side placeholder body for chat pushes (ChatMessageSenderService) — not real
 * content. Keep in sync with the same literal in the iOS NotificationServiceExtension.
 */
private const val CONTENTLESS_PLACEHOLDER = "You have a new message"

/** Budget for the in-app message resolve on push receipt (#859) before falling back to the
 *  generic body — a single-message local read or server header fetch must fit comfortably. */
private const val NOTIFICATION_RESOLVE_TIMEOUT_MS = 4_000L

// Same literals as the iOS NotificationServiceExtension's redacted notification.
private const val APP_TITLE = "Homebase"
private const val REDACTED_BODY = "New notification"

private val NOTIFICATION_LABELS = ChatNotificationLabels(
    appTitle = APP_TITLE,
    redactedBody = REDACTED_BODY,
    senderPrefix = { sender, text -> TranslationUtil.getString(MR.string.chat_preview_sender_prefix, sender, text) },
)

/**
 * Resolves the companion-app redirect event, AWAITING auth restoration so a tap
 * from a killed app isn't dropped while `YouAuthFlowManager.restoreSession()` is
 * still loading credentials — the cold-start counterpart of the background-sync
 * race closed by [awaitAuthRestored]. The own-identity domain is read from the
 * resolved [YouAuthState.Authenticated]; returns null when auth does not resolve
 * to Authenticated within [timeout] (logged out / wedged restore) or the app is
 * not a companion.
 *
 * Extracted as a top-level suspend function so it's unit-testable with virtual
 * time, without constructing NotificationService's dependency graph.
 */
internal suspend fun resolveCompanionAppUrlEvent(
    appId: String,
    authState: StateFlow<YouAuthState>,
    typeId: String,
    tagId: String,
    timeout: Duration,
): NotificationNavigationEvent.OpenUrl? {
    val resolved = awaitAuthRestored(authState, timeout)
    val ownDomain = (resolved as? YouAuthState.Authenticated)?.identity?.domainName
    return buildCompanionAppUrlEvent(appId, ownDomain, typeId, tagId)
}

/**
 * Central notification service that wraps KMPNotifier and handles incoming push/local
 * notifications. Register as a singleton in Koin.
 */
class NotificationService(
    private val api: PushNotificationApi,
    private val scope: CoroutineScope,
    private val contactInfo: ContactInfoGateway,
    private val userPreferences: UserPreferences,
    private val credentialsManager: CredentialsManager,
    private val pendingNotificationTap: PendingNotificationTap,
    private val notificationBackend: NotificationBackend,
    private val eventBus: EventBus,
    /**
     * Narrow seam onto [id.homebase.api.youauth.YouAuthFlowManager.authState] so
     * a companion-app tap can await credential restoration (cold-start race).
     * A `StateFlow<YouAuthState>` rather than the whole manager keeps the
     * resolver unit-testable — same pattern as [id.homebase.core.sync.BackgroundSyncOrchestrator].
     */
    private val authState: StateFlow<YouAuthState>,
    /**
     * Resolves real chat message content in-app for the notification body (#859). Optional —
     * null on platforms/builds that don't provide it (iOS NSE, tests), where the generic body
     * is kept. Injected from homebase-chat via [NotificationMessageResolver].
     */
    private val messageResolver: NotificationMessageResolver? = null,
    private val replacedSignIns: Flow<ApiCredentials>,
    private val httpClient: HttpClient,
    private val hasPush: Boolean = !isDesktop(),
) : AppNavigator {

    private val sendInOrder = Mutex()
    private val stateNotHeldAcrossNetwork = Mutex()
    @kotlin.concurrent.Volatile
    private var acceptedThisProcess: String? = null
    private val registrationsRunning = MutableStateFlow(0)
    @kotlin.concurrent.Volatile
    private var unsubscribeGeneration = 0
    // iOS can have no token yet when the foreground asks: the next report then sends it.
    @kotlin.concurrent.Volatile
    private var refreshWanted = false
    @kotlin.concurrent.Volatile
    private var loggingOut = false

    private val pushHandover = object : PushHandoverSteps {
        override val hasPush = this@NotificationService.hasPush
        override suspend fun pushToken() = getToken()
        override suspend fun subscribeCurrent(token: String) = registerTokenSuspend(token, Send.Always)
        override suspend fun unsubscribeReplaced(replaced: ApiCredentials) {
            try {
                PushNotificationApi(httpClient, credentialsFor(replaced)).unsubscribe()
            } catch (_: NotFoundException) {
            }
        }
        override suspend fun deleteReplaced(replaced: ApiCredentials) =
            ClientRegistrationApi(httpClient, credentialsFor(replaced)).deleteThisClient()

        @OptIn(ExperimentalStdlibApi::class)
        override fun markPendingRemoval(replaced: ApiCredentials) {
            userPreferences.pushPendingRemoval =
                "${replaced.domain}|${replaced.clientAccessToken}|${replaced.sharedSecret.unsafeBytes.toHexString()}"
        }
        override fun clearPendingRemoval() {
            userPreferences.pushPendingRemoval = null
        }

        private suspend fun credentialsFor(replaced: ApiCredentials) = CredentialsManager().apply { setActiveCredentials(replaced) }
    }

    private var isListening = false
    private val richDisplayer = RichNotificationDisplayer()

    /** Per-conversation message count for notification summary display. */
    private val counts = ConversationNotificationCounts()

    /** Chime cooldown: suppress alert sounds within this window. */
    private val ALERT_COOLDOWN = 15.minutes
    private var lastAlertMark = TimeSource.Monotonic.markNow() - ALERT_COOLDOWN

    // Channel (not SharedFlow) so a notification tap on cold start is queued until the
    // UI collector attaches, rather than dropped (MutableSharedFlow with replay=0 discards
    // emissions that happen before the first subscriber subscribes).
    private val _navigationEvents = Channel<NotificationNavigationEvent>(Channel.BUFFERED)
    val navigationEvents: Flow<NotificationNavigationEvent> = _navigationEvents.receiveAsFlow()

    /** Set by the UI layer to indicate whether the app is in the foreground. */
    var isAppInForeground: Boolean = false
        set(value) {
            if (value && !field) {
                // App opened — reset alert cooldown so the next background
                // notification plays a sound immediately.
                lastAlertMark = TimeSource.Monotonic.markNow() - ALERT_COOLDOWN
            }
            field = value
        }

    init {
        startListening()
        scope.launch {
            combine(ActiveConversation.conversation, ActiveConversation.chatsInFront) { id, inFront -> id.takeIf { inFront } }
                .distinctUntilChanged()
                .collect { id -> if (id != null) clearConversationNotifications(id.toString(), ClearReason.Opened) }
        }
        scope.launch {
            replacedSignIns.collect { handOverPush(it, pushHandover) }
        }
        // Logout: drop per-conversation unread counts and the chime cooldown so the
        // previous identity's notification summary state doesn't carry into the next.
        scope.launch {
            eventBus.events.collect { event ->
                if (event is BackendEvent.SessionEnded) reset()
            }
        }
        // Route clicks from platform backends (Nucleus on JVM) through the shared
        // NotificationEntry so every platform's tap path lands in the same place,
        // with the same defensive-sync semantics. Lazy Koin lookup avoids a
        // construction-time circular dep: NotificationEntry holds a
        // NotificationService reference, so this side can only resolve it after
        // Koin has wired both. By the time the click handler fires (in response
        // to a user gesture) Koin has long since completed its graph.
        NotificationClickRouter.handler = { data -> NotificationEntry.fromKoin().onNotificationTappedAsync(data) }
    }

    /** Forgets one conversation's summary count and cancels its notification and group summary. */
    fun clearConversationNotifications(conversationId: String, reason: ClearReason) {
        counts.clear(conversationId)
        BadgeManager.cancelConversationNotifications(conversationId)
        Logger.i(tag = "NotificationService") {
            "cleared notifications convo=$conversationId reason=${reason.name.replaceFirstChar { it.lowercase() }}"
        }
    }

    /** Logout: clear all accumulated per-conversation counts and reset the chime cooldown. */
    fun reset() {
        counts.clearAll()
        BadgeManager.cancelAll()
        lastAlertMark = TimeSource.Monotonic.markNow() - ALERT_COOLDOWN
    }

    /**
     * Initializes notification listeners. Call after the platform backend has
     * been initialized at the entry point (e.g. NotifierManager.initialize()
     * on Android/JVM/iOS).
     */
    fun startListening() {
        if (isListening) return
        isListening = true

        notificationBackend.addListener(object : NotificationListener {
            override fun onNewToken(token: String) {
                Logger.i(tag = "NotificationService") { "New push token: $token" }
                registerToken(token, Send.IfChanged)
            }

            override fun onPushNotificationWithPayloadData(
                title: String?, body: String?, data: PayloadData
            ) {
                Logger.i(tag = "NotificationService") {
                    "Push received — payload keys=${data.keys}"
                }
                handleIncomingPayload(data)
            }

            override fun onNotificationClicked(data: PayloadData) {
                Logger.i(tag = "NotificationService") { "Notification clicked — payload keys=${data.keys}" }
                // Route through NotificationEntry so iOS taps (which arrive via
                // KMPNotifier) hit the same defensive-sync path as Android /
                // Desktop taps. See NotificationClickRouter.handler comment above.
                NotificationEntry.fromKoin().onNotificationTappedAsync(data)
            }

            override fun onPushNotification(title: String?, body: String?) {
                Logger.i(tag = "NotificationService") {
                    "Push received without payload"
                }
            }

            override fun onPayloadData(data: PayloadData) {
                Logger.i(tag = "NotificationService") { "Payload received — keys=${data.keys}" }
                handleIncomingPayload(data)
            }
        })

        notificationBackend.setLogger { message -> Logger.d(tag = "KMPNotifier") { message } }
        // A token that changed while nothing listened (iOS before the first unlock) isn't replayed: compare, locally.
        if (hasPush) launchRegistration {
            if (awaitAuthRestored(authState, 10.seconds) !is YouAuthState.Authenticated) return@launchRegistration
            retryPendingReplacedRemoval()
            getToken()?.let { registerToken(it, Send.IfChanged) }
        }
    }

    /** Once per process, from the foreground session, even unchanged: the server may have lost it. */
    fun registerCurrentToken() {
        loggingOut = false
        refreshWanted = true
        launchRegistration { getToken()?.let { registerToken(it, Send.UnlessDoneThisProcess) } }
    }

    @kotlin.concurrent.Volatile
    private var voipToken: String? = null

    /** PushKit token from iOS; re-registers the subscription so the server learns it next to the FCM token. */
    fun onVoipToken(token: String) {
        voipToken = token
        Logger.i(tag = "NotificationService") { "VoIP token received (${token.length} chars)" }
        launchRegistration { getToken()?.let { registerToken(it, Send.IfChanged) } }
    }

    fun onVoipTokenInvalidated() {
        voipToken = null
        userPreferences.pushVoipToken = null
        Logger.i(tag = "NotificationService") { "VoIP token invalidated" }
        launchRegistration {
            // A send that checked voipToken just before the invalidation may have stored the dead token back.
            stateNotHeldAcrossNetwork.withLock { if (voipToken == null) userPreferences.pushVoipToken = null }
            getToken()?.let { registerToken(it, Send.IfChanged) }
        }
    }

    /**
     * Called from platform FCM service when a new token is received.
     * Forwards to the same listener path as KMPNotifier's built-in service.
     */
    fun onNewFcmToken(token: String) {
        Logger.i(tag = "NotificationService") { "New push token (from FCM service): $token" }
        registerToken(token, Send.IfChanged)
    }

    /**
     * Called from platform FCM service when a message is received.
     * Since DriveFcmService overrides KMPNotifier's MyFirebaseMessagingService,
     * we handle the payload directly here.
     */
    fun onFcmMessageReceived(title: String?, body: String?, data: Map<String, String>) {
        Logger.i(tag = "NotificationService") {
            "FCM message received — payload keys=${data.keys}"
        }
        handleIncomingPayload(data)
    }

    // iOS reports its tokens on every start (PushKit, Firebase's delegate): [Send] decides what reaches the server.
    private fun registerToken(token: String, send: Send) {
        val since = unsubscribeGeneration
        launchRegistration {
            val maxAttempts = 5
            var attempt = 0
            while (attempt < maxAttempts) {
                if (loggingOut || !credentialsManager.hasActiveCredentials()) {
                    Logger.i(tag = "NotificationService") {
                        "Not authenticated — skipping token registration"
                    }
                    return@launchRegistration
                }
                try {
                    registerTokenSuspend(token, send, since)
                    return@launchRegistration
                } catch (e: Exception) {
                    attempt++
                    Logger.e(tag = "NotificationService") {
                        "Failed to register token (attempt $attempt/$maxAttempts): ${e.message}"
                    }
                    if (attempt < maxAttempts) {
                        val delayMs = (1000L * (1 shl (attempt - 1))).coerceAtMost(16_000L)
                        Logger.i(tag = "NotificationService") {
                            "Retrying token registration in ${delayMs}ms..."
                        }
                        delay(delayMs)
                    }
                }
            }
            Logger.e(tag = "NotificationService") {
                "Token registration failed after $maxAttempts attempts"
            }
        }
    }

    private enum class Send { IfChanged, UnlessDoneThisProcess, Always }

    private fun launchRegistration(block: suspend () -> Unit) {
        registrationsRunning.update { it + 1 }
        // ATOMIC: runs to its finally even on a cancelled scope, so the count can't stick.
        scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                block()
            } finally {
                registrationsRunning.update { it - 1 }
            }
        }
    }

    internal suspend fun awaitRegistrations() {
        registrationsRunning.first { it == 0 }
    }

    private suspend fun registerTokenSuspend(reported: String, send: Send = Send.Always, since: Int? = null): Unit = sendInOrder.withLock {
        // A report can predate a rotation, or a retry outlive one: send the token that is current now.
        val token = getToken() ?: reported
        val platformName = Platform.osName
        val friendlyName = "${Platform.osName} | ${Platform.osVersion}"
        // The server keeps a subscription per sign-in, not per identity.
        val signIn = credentialsManager.getActiveCredentials()?.let { "${it.domain}#${it.clientAccessToken.hashCode()}" }
        // Until PushKit replays in this process, reuse the stored VoIP token. Cleared on unsubscribe
        // so a backup restore can't carry a stale token past the first PushKit report.
        val voip = voipToken ?: userPreferences.pushVoipToken?.substringAfterLast('|')
        val subscription = "$signIn|$token|$voip|$friendlyName"
        val sentIn = stateNotHeldAcrossNetwork.withLock {
            if (since != null && since != unsubscribeGeneration) return@withLock null
            when (if (send == Send.IfChanged && refreshWanted) Send.UnlessDoneThisProcess else send) {
                Send.IfChanged -> if (subscription == userPreferences.pushSubscription) return@withLock null
                Send.UnlessDoneThisProcess -> if (subscription == acceptedThisProcess) return@withLock null
                Send.Always -> Unit
            }
            unsubscribeGeneration
        } ?: run {
            Logger.i(tag = "NotificationService") { "Registration skipped — subscription unchanged ($friendlyName)" }
            return@withLock
        }
        Logger.i(tag = "NotificationService") { "Registering token with server... ($friendlyName, voip=${voip != null})" }
        api.subscribe(deviceToken = token, devicePlatform = platformName, friendlyName = friendlyName, voipDeviceToken = voip)
        stateNotHeldAcrossNetwork.withLock {
            if (sentIn != unsubscribeGeneration) return@withLock
            userPreferences.pushSubscription = subscription
            // Only PushKit's live token is stored: one invalidated during the send stays cleared.
            if (voip != null && voip == voipToken) userPreferences.pushVoipToken = voip
            acceptedThisProcess = subscription
        }
        Logger.i(tag = "NotificationService") { "Token registered successfully" }
    }

    private suspend fun unsubscribe() {
        api.unsubscribe()
        stateNotHeldAcrossNetwork.withLock {
            unsubscribeGeneration++
            userPreferences.pushSubscription = null
            userPreferences.pushVoipToken = null
            acceptedThisProcess = null
        }
    }

    @OptIn(ExperimentalStdlibApi::class)
    private suspend fun retryPendingReplacedRemoval() {
        val stored = userPreferences.pushPendingRemoval ?: return
        val parts = stored.split('|', limit = 3)
        if (parts.size != 3) {
            userPreferences.pushPendingRemoval = null
            return
        }
        val replaced = try {
            ApiCredentials.create(OdinId(parts[0]), parts[1], SecureByteArray(parts[2].hexToByteArray()))
        } catch (_: Exception) {
            userPreferences.pushPendingRemoval = null
            return
        }
        Logger.i(tag = "NotificationService") { "Retrying pending replaced removal for ${parts[0]}" }
        try {
            pushHandover.unsubscribeReplaced(replaced)
            try { pushHandover.deleteReplaced(replaced) } catch (_: NotFoundException) { }
            userPreferences.pushPendingRemoval = null
            Logger.i(tag = "NotificationService") { "Pending replaced removal succeeded" }
        } catch (e: Exception) {
            Logger.w(tag = "NotificationService") { "Pending replaced removal still failing: ${e.message}" }
        }
    }

    /** Parses the raw payload data map and creates a local notification display. */
    private fun handleIncomingPayload(data: PayloadData) {
        scope.launch {
            try {
                val dataString = data["data"] as? String ?: return@launch
                val notification = OdinSystemSerializer.deserialize<PushNotification>(dataString)

                if (PushInterceptors.tryHandle(notification)) return@launch
                if (notification.options.silent) return@launch

                val conversationId = resolveConversationId(notification)
                if (suppressedWhileViewing(conversationId)) return@launch
                val contentLevel =
                    NotificationContentLevel.fromCode(userPreferences.notificationContentLevel)
                val showsRealContent = contentLevel.showsContent

                val (displayName, resolved, senderImageBytes) = coroutineScope {
                    val name = async { resolveSenderName(notification.senderId) }
                    val preview = async { resolveChatPreview(notification, withImage = showsRealContent) }
                    val avatar = async {
                        if (!contentLevel.showsNames) return@async null
                        try {
                            withTimeout(5_000) { contactInfo.avatarBytes(OdinId(notification.senderId)) }
                        } catch (_: Exception) {
                            null
                        }
                    }
                    Triple(name.await(), preview.await(), avatar.await())
                }
                // Again after the resolve, which can take seconds: the user may have opened the chat meanwhile.
                if (suppressedWhileViewing(conversationId)) return@launch
                val decryptedMessage = resolved?.preview ?: notification.options.unEncryptedMessage

                // Real content only — not the sender-side placeholder (and not the
                // NotificationBodyFormer fallback used when decryptedMessage is null).
                val hasContent = !decryptedMessage.isNullOrEmpty() &&
                        decryptedMessage != CONTENTLESS_PLACEHOLDER

                val appName = notification.appDisplayName ?: "Homebase"

                // Use decrypted message if available, otherwise format from payload
                val bodyText = decryptedMessage?.replace(notification.senderId, displayName)
                    ?: NotificationBodyFormer.form(
                        payload = notification,
                        hasMultiple = false,
                        appName = appName,
                        senderName = displayName
                    )

                val chat = if (conversationId != null) {
                    chatNotificationContent(contentLevel, displayName, resolved?.groupTitle, bodyText, NOTIFICATION_LABELS)
                } else null

                val (displayTitle, displayBody) = when {
                    chat != null -> chat.title to chat.body
                    showsRealContent -> appName to bodyText
                    contentLevel.showsNames -> displayName to REDACTED_BODY
                    else -> APP_TITLE to REDACTED_BODY
                }

                // Track per-conversation message count for summary display
                val messageCount = if (conversationId != null) {
                    counts.increment(conversationId)
                } else 1

                // When real content is shown, keep the per-message body and let the Android
                // displayer stack the recent messages (MessagingStyle). Only collapse to a
                // count at the redacted levels, where there's no content to show anyway.
                val finalBody = notificationBody(displayBody, messageCount, showsRealContent)

                // Chime cooldown: suppress alert sound if one played recently
                val shouldAlert = lastAlertMark.elapsedNow() >= ALERT_COOLDOWN

                // Determine notification channel based on app type
                val channelId = resolveChannelId(notification.options.appId)

                // Build payload data for round-tripping through notification tap
                val payloadMap = data.entries.associate { it.key to it.value.toString() }

                val richData = RichNotificationData(
                    notificationId = notification.options.conversationNotificationId,
                    channelId = channelId,
                    conversationId = conversationId,
                    title = displayTitle,
                    body = finalBody,
                    senderName = displayName,
                    senderId = notification.senderId,
                    senderImageBytes = senderImageBytes,
                    timestamp = notification.created,
                    payloadData = payloadMap,
                    silent = !shouldAlert,
                    hasContent = hasContent,
                    showsRealContent = showsRealContent,
                    isGroupConversation = chat?.groupTitle != null,
                    groupTitle = chat?.groupTitle,
                    messageText = chat?.messageText?.let { notificationBody(it, messageCount, showsRealContent) } ?: finalBody,
                    imageBytes = resolved?.imageBytes?.takeIf { chat != null },
                )

                if (isIos()) {
                    // iOS: the Notification Service Extension owns both the visible
                    // notification and the badge. It runs for every mutable-content push
                    // whether or not this process is alive, so counting here double-counts.
                } else {
                    // Android + Desktop (Windows/macOS/Linux): display rich notification
                    // from app code. On desktop this routes through Nucleus via
                    // RichNotificationDisplayer.
                    if (shouldAlert) lastAlertMark = TimeSource.Monotonic.markNow()
                    showRichNotification(richData)
                    // In the foreground AppViewModel keeps the badge at the real unread total.
                    if (!isAppInForeground) BadgeManager.increment()
                }
            } catch (e: Exception) {
                Logger.e(tag = "NotificationService") {
                    "Failed to parse notification: ${e.message}"
                }
            }
        }
    }

    /**
     * The user is looking at [conversationId]: it's open in Chats. No alert for it then, on any platform: Android and
     * desktop check before posting, iOS in `willPresent` via [shouldPresentInForeground]. Web's service worker shows
     * every push and can't ask.
     */
    private fun isViewing(conversationId: String): Boolean =
        ActiveConversation.chatsInFront.value &&
            conversationId == ActiveConversation.conversation.value?.toString()

    private fun suppressedWhileViewing(conversationId: String?): Boolean {
        if (conversationId == null || !isAppInForeground || !isViewing(conversationId)) return false
        Logger.d(tag = "NotificationService") { "Suppressing notification — its conversation is open" }
        counts.clear(conversationId)
        return true
    }

    fun shouldPresentInForeground(data: PayloadData): Boolean {
        val json = data["data"] as? String ?: return false
        val notification = runCatching { OdinSystemSerializer.deserialize<PushNotification>(json) }.getOrNull()
            ?: return false
        if (notification.options.silent || PushInterceptors.owns(notification)) return false
        val conversationId = resolveConversationId(notification) ?: return true
        return !isViewing(conversationId)
    }

    private suspend fun resolveSenderName(senderId: String): String =
        runCatching { contactInfo.displayName(OdinId(senderId)) }.getOrNull() ?: senderId

    /**
     * In-app resolve+decrypt of the referenced chat message (#859) through the same decrypt +
     * typed-preview pipeline as the chat UI. Bounded so the push handler stays within budget; a
     * miss/timeout/failure returns null and the caller keeps the sender-provided body.
     */
    private suspend fun resolveChatPreview(notification: PushNotification, withImage: Boolean): NotificationMessagePreview? {
        val resolver = messageResolver ?: return null
        if (resolveConversationId(notification) == null) return null
        val (conversationId, messageId) =
            extractChatTapIds(notification.options.typeId, notification.options.tagId) ?: return null
        return try {
            withTimeoutOrNull(NOTIFICATION_RESOLVE_TIMEOUT_MS) {
                resolver.resolvePreview(conversationId, messageId, withImage)
            }?.takeIf { it.preview.isNotBlank() }
        } catch (e: Exception) {
            Logger.w(tag = "NotificationService") {
                "in-app notification content resolve failed: ${e::class.simpleName}"
            }
            null
        }
    }

    /** Resolves the notification channel based on the app type. */
    private fun resolveChannelId(appId: String): String = when (appId) {
        AppConfig.APP_ID, MAIL_APP_ID, COMMUNITY_APP_ID -> "messages"
        FEED_APP_ID -> "feed"
        OWNER_APP_ID -> "social"
        else -> "messages"
    }

    /** Extracts conversation ID for chat notifications. */
    private fun resolveConversationId(notification: PushNotification): String? {
        val appId = notification.options.appId
        if (appId != AppConfig.APP.id.toString()) return null
        // Moments posts/comments ride on the chat appId (this is the chat app) but
        // are not conversations. Excluding them keeps moment pushes from being
        // counted into a chat conversation's summary or cancelled as chat notifications.
        if (isMomentsPush(notification.options.typeId, notification.options.tagId)) return null
        return notification.options.typeId
    }

    /** Logs and queues a navigation event onto the buffered nav Channel. */
    private fun emitNavigationEvent(event: NotificationNavigationEvent) {
        Logger.i(tag = "NotificationService") { "navigationEvent emit: $event" }
        _navigationEvents.trySend(event)
    }

    /**
     * Handles notification tap — emits navigation event for the UI layer.
     * Called from KMPNotifier's onNotificationClicked callback and also
     * directly from platform code (e.g., MainActivity) for custom notifications.
     */
    fun handleNotificationClicked(data: PayloadData) {
        try {
            val dataString = data["data"] as? String ?: return
            val notification = OdinSystemSerializer.deserialize<PushNotification>(dataString)
            val appId = notification.options.appId
            val typeId = notification.options.typeId
            val tagId = notification.options.tagId
            // Instrumentation: capture exactly what the backend delivered so we can
            // confirm whether a moments-comment push arrives with its sentinel tagId
            // intact, or whether the server rewrote/validated tagId in transit.
            Logger.i(tag = "NotificationService") {
                "tap payload: appId=$appId typeId=$typeId tagId=$tagId sender=${notification.senderId}"
            }
            val momentsTap = if (appId == AppConfig.APP.id.toString()) {
                resolveMomentsTap(typeId, tagId)
            } else null
            val connectionRequestTap =
                buildConnectionRequestTapEvent(appId, typeId, notification.senderId)
            when {
                // Moments posts/comments ride on the chat appId but are routed to the
                // moments detail (reels) screen, not ChatList. A post carries
                // typeId == tagId; a comment carries the sentinel tagId (and opens with
                // comments expanded). A chat message has distinct conversationId/
                // messageId, so this can't shadow a real chat tap. Checked first since
                // it's a stricter chat-appId case.
                momentsTap != null -> {
                    Logger.i(tag = "NotificationService") {
                        "Moments tap — opening moment=${momentsTap.momentId} " +
                                "openComments=${momentsTap.openComments}"
                    }
                    emitNavigationEvent(
                        NotificationNavigationEvent.OpenMoment(
                            momentId = momentsTap.momentId,
                            openComments = momentsTap.openComments,
                        )
                    )
                }

                appId == AppConfig.APP.id.toString() -> {
                    // Only set the pending tap when BOTH conversationId and
                    // messageId are present — a messageId-less payload is
                    // ambient "new activity" and should not auto-navigate
                    // into a specific conversation. The Channel emission
                    // still fires so AppNavHost pops back to ChatList.
                    val ids = extractChatTapIds(typeId, tagId)
                    if (ids != null) {
                        Logger.i(tag = "NotificationService") {
                            "Setting pendingNotificationTap convo=${ids.first} msg=${ids.second}"
                        }
                        pendingNotificationTap.set(ids.first, ids.second)
                    } else {
                        Logger.i(tag = "NotificationService") {
                            "Chat tap without full (convoId, messageId) — " +
                                    "typeId=$typeId tagId=$tagId; no auto-navigate"
                        }
                    }
                    // Tapping clears only this conversation's notifications + count,
                    // leaving other senders' notifications in the tray.
                    clearConversationNotifications(typeId, ClearReason.Tapped)
                    emitNavigationEvent(NotificationNavigationEvent.OpenConversation(typeId))
                }

                // An incoming connection request is reviewable in-app (contact detail shows the
                // requester's public profile as the connection review), so it opens
                // there instead of bouncing to the owner web console like the owner app's other
                // notifications. Sits ahead of the companion branch, which OWNER_APP_ID would
                // otherwise claim; a payload with no sender leaves this null and falls through to
                // it unchanged, since without a domain there's no contact to open.
                connectionRequestTap != null -> {
                    Logger.i(tag = "NotificationService") {
                        "Connection-request tap — opening contact detail for " +
                                connectionRequestTap.odinId
                    }
                    emitNavigationEvent(connectionRequestTap)
                }

                appId == FEED_APP_ID ->
                    emitNavigationEvent(buildFeedTapEvent(tagId, userPreferences.useNativeFeed))

                appId in COMPANION_APP_IDS -> {
                    // Community, owner and mail open the *logged-in* identity's
                    // own web app in the browser (see buildCompanionAppUrlEvent) —
                    // never the sender's host. Resolve the domain by AWAITING auth
                    // restoration so a tap from a KILLED app isn't dropped while
                    // restoreSession() is still loading credentials (cold-start
                    // race). Emit off the injected scope into the buffered nav
                    // Channel, which queues the event until the UI collector attaches.
                    scope.launch {
                        val event = resolveCompanionAppUrlEvent(
                            appId = appId,
                            authState = authState,
                            typeId = typeId,
                            tagId = tagId,
                            timeout = COMPANION_AUTH_RESTORE_TIMEOUT,
                        )
                        if (event != null) {
                            emitNavigationEvent(event)
                        } else {
                            Logger.w(tag = "NotificationService") {
                                "Companion tap produced no navigation " +
                                        "(credentials unavailable) appId=$appId"
                            }
                        }
                    }
                }

                else -> Logger.w(tag = "NotificationService") {
                    "No navigationEvent produced from click (appId unmatched: $appId)"
                }
            }
        } catch (e: Exception) {
            Logger.e(tag = "NotificationService") {
                "Failed to handle notification click: ${e.message}"
            }
        }
    }

    /** Navigate to a specific conversation (used for deep links and share shortcuts). */
    override fun navigateToConversation(
        conversationId: String,
        source: NotificationNavigationEvent.OpenConversation.Source,
    ) {
        emitNavigationEvent(NotificationNavigationEvent.OpenConversation(conversationId, source))
    }

    /** Navigate to the moments composer (used for the "New Moment" share deep link). */
    override fun navigateToMomentCompose() {
        emitNavigationEvent(NotificationNavigationEvent.OpenMomentCompose)
    }

    /** Navigate to the WebDrop composer (used for the "New WebDrop" share deep link). */
    override fun navigateToWebDropCompose() {
        emitNavigationEvent(NotificationNavigationEvent.OpenWebDropCompose)
    }

    override fun navigateToPostCompose() {
        emitNavigationEvent(NotificationNavigationEvent.OpenPostCompose)
    }

    override fun navigateToFilesyncShare() {
        emitNavigationEvent(NotificationNavigationEvent.OpenFilesyncShare)
    }

    override fun navigateToVaultAdd() {
        emitNavigationEvent(NotificationNavigationEvent.OpenVaultAdd)
    }

    override fun navigateToSharePicker() {
        emitNavigationEvent(NotificationNavigationEvent.OpenSharePicker)
    }

    fun navigateToApp(route: Route) {
        emitNavigationEvent(NotificationNavigationEvent.OpenApp(route))
    }

    /** Displays a rich notification using platform-specific APIs. */
    private fun showRichNotification(data: RichNotificationData) {
        try {
            richDisplayer.show(data)
        } catch (e: Exception) {
            Logger.e(tag = "NotificationService") {
                "Rich notification failed, falling back: ${e.message}"
            }
            showLocalNotification(
                title = data.title, body = data.body, payloadData = data.payloadData
            )
        }
    }

    /** Displays a local notification using the platform backend (fallback). */
    fun showLocalNotification(
        title: String,
        body: String,
        payloadData: Map<String, String> = emptyMap(),
    ) {
        notificationBackend.showLocalNotification(
            id = Random.nextInt(0, Int.MAX_VALUE),
            title = title,
            body = body,
            payloadData = payloadData,
        )
    }

    /** Verifies the server-side push subscription against the local FCM token.
     *  Self-healing: if a token mismatch is detected (e.g. FCM rotated the token
     *  after the last registration), the current local token is re-registered
     *  and verification is retried once. */
    suspend fun verifySubscription(): SubscriptionVerificationDetail {
        val localToken = getToken()
        val subscription = api.getSubscription()

        val status = checkSubscription(subscription, localToken)

        // Only self-heal when the server has a stale token (value mismatch).
        // If the server returned null, that's a server-side bug — don't retry.
        if (status == SubscriptionVerificationStatus.TOKEN_MISMATCH
            && localToken != null
            && subscription?.firebaseDeviceToken != null
        ) {
            Logger.i(tag = "NotificationService") {
                "Subscription verification: TOKEN_MISMATCH — re-registering local token"
            }
            try {
                registerTokenSuspend(localToken, Send.Always)
                val updatedLocal = getToken()
                val updated = api.getSubscription()
                val healedStatus = checkSubscription(updated, updatedLocal)
                Logger.i(tag = "NotificationService") { "Subscription verification after re-register: $healedStatus" }
                return SubscriptionVerificationDetail(
                    status = healedStatus,
                    serverToken = updated?.firebaseDeviceToken,
                    friendlyName = updated?.friendlyName,
                )
            } catch (e: Exception) {
                Logger.e(tag = "NotificationService") { "Re-register failed: ${e.message}" }
            }
        }

        Logger.i(tag = "NotificationService") { "Subscription verification: $status" }
        return SubscriptionVerificationDetail(
            status = status,
            serverToken = subscription?.firebaseDeviceToken,
            friendlyName = subscription?.friendlyName,
        )
    }

    private fun checkSubscription(
        subscription: PushSubscriptionResponse?,
        localToken: String?
    ): SubscriptionVerificationStatus = when {
        subscription == null -> SubscriptionVerificationStatus.NOT_REGISTERED
        localToken == null -> SubscriptionVerificationStatus.NO_LOCAL_TOKEN
        subscription.firebaseDeviceToken == null -> SubscriptionVerificationStatus.TOKEN_MISMATCH
        subscription.firebaseDeviceToken != localToken -> SubscriptionVerificationStatus.TOKEN_MISMATCH
        else -> SubscriptionVerificationStatus.OK
    }

    /** Gets the current push notification token, or null if not available. */
    suspend fun getToken(): String? {
        return try {
            notificationBackend.getPushToken()
        } catch (e: Exception) {
            Logger.w(tag = "NotificationService") { "Failed to get push token: ${e.message}" }
            null
        }
    }

    /** Block new registrations until the next sign-in; call before [deleteToken] on logout. */
    fun markLoggingOut() { loggingOut = true }

    /** Deletes the current push notification token and unsubscribes from server. */
    suspend fun deleteToken() {
        try {
            Logger.i(tag = "NotificationService") { "Unsubscribing token..." }
            unsubscribe()
            notificationBackend.deletePushToken()
            Logger.i(tag = "NotificationService") { "Token deleted and unsubscribed" }
        } catch (e: Exception) {
            Logger.w(tag = "NotificationService") { "Failed to delete token/unsubscribe: ${e.message}" }
        }
    }

    /** Re-registers push notifications by deleting and re-fetching the token.
     *  Returns Result.success with the new token, or Result.failure with the error.
     *  Unlike the public deleteToken()/getToken(), errors are NOT swallowed here
     *  so the caller gets proper feedback. */
    suspend fun reRegister(): Result<String?> {
        return try {
            Logger.i(tag = "NotificationService") { "Re-registering: unsubscribing old token..." }
            unsubscribe()
            notificationBackend.deletePushToken()

            Logger.i(tag = "NotificationService") { "Re-registering: fetching new token..." }
            val newToken = notificationBackend.getPushToken()
            if (newToken != null) {
                registerTokenSuspend(newToken, Send.Always)
            }
            Result.success(newToken)
        } catch (e: Exception) {
            Logger.e(tag = "NotificationService") { "Re-register failed: ${e.message}" }
            Result.failure(e)
        }
    }

    /** Fire-and-forget re-registration that runs in the service's own long-lived scope,
     *  surviving ViewModel destruction (e.g. navigation away from login screen). */
    fun reRegisterAsync() {
        scope.launch { reRegister() }
    }
}

/**
 * Mirrors Android's `Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` bit. Callers
 * pass `intent.flags`; a non-zero AND means the Intent comes from the recents
 * history stack (launcher resume after process death) rather than a fresh
 * notification tap. In that case the launching Intent's notification extras
 * are stale and should not re-fire navigation.
 */
const val FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY: Int = 0x00100000

fun isReplayedFromHistory(flags: Int): Boolean =
    (flags and FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0

/**
 * Outcome of inspecting an Android notification-tap Intent. [Skip] means the
 * Intent is either a recents/launcher replay or doesn't carry the tap marker;
 * either way, the caller must not invoke [NotificationService.handleNotificationClicked].
 * [Process] means the Intent is a fresh, marked tap and the payload should be
 * forwarded to NotificationService.
 */
sealed interface NotificationIntentDecision {
    data object Skip : NotificationIntentDecision
    data class Process(val payload: PayloadData) : NotificationIntentDecision
}

/**
 * Decides whether a notification-tap Intent should be processed. Pure function —
 * no Activity, no Intent — so it's reachable from JVM unit tests. The Android
 * call site reads `intent.flags`, `intent.getBooleanExtra(EXTRA_NOTIFICATION_TAP)`,
 * and `intent.extras` and routes through this.
 *
 * Skip when:
 *  - `flags` carries [FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY] (Android resumed the
 *    activity from recents/launcher and handed back the original launching Intent
 *    — the extras are stale; this is the bug from homebase.log 2026-05-01 08:05:49).
 *  - The Intent doesn't carry the notification-tap marker (deep links, normal app
 *    launches, etc.).
 */
fun decideNotificationIntent(
    flags: Int,
    isMarkedAsTap: Boolean,
    payload: PayloadData,
): NotificationIntentDecision = when {
    isReplayedFromHistory(flags) -> NotificationIntentDecision.Skip
    !isMarkedAsTap -> NotificationIntentDecision.Skip
    else -> NotificationIntentDecision.Process(payload)
}

/**
 * Parses a chat notification's `typeId` (conversation) and `tagId`
 * (message) into Uuids. Returns null if either is missing or malformed
 * — the caller then skips setting the pending tap and the user lands
 * on ChatList without an auto-jump.
 *
 * Extracted for unit testability (handleNotificationClicked has too
 * many collaborators to mock directly).
 */
internal fun extractChatTapIds(typeId: String, tagId: String): Pair<Uuid, Uuid>? {
    val convoUuid = Uuid.parseOrNull(typeId) ?: return null
    val msgUuid = tagId.takeIf { it.isNotBlank() }?.let { Uuid.parseOrNull(it) }
        ?: return null
    return convoUuid to msgUuid
}

/** What a tapped Moments push resolves to: which moment to open, and whether to expand comments. */
internal data class MomentsTapTarget(val momentId: String, val openComments: Boolean)

/**
 * Resolves a chat-appId push to a Moments tap target, or null when it's an ordinary
 * chat message. Moments must keep the chat appId (the backend rejects a push whose
 * appId isn't the registered app — this *is* the chat app), so they're told apart by
 * their id shape:
 *  - comment → `tagId == `[MOMENT_COMMENT_TAG_SENTINEL]; open the moment (`typeId`)
 *    with the comments sheet expanded.
 *  - post    → `typeId == tagId` (== momentId); open the moment.
 *  - chat    → distinct conversationId (`typeId`) / messageId (`tagId`), neither the
 *    sentinel → null.
 *
 * Used both to route the tap and to keep moments out of chat suppression/counting.
 */
internal fun resolveMomentsTap(typeId: String, tagId: String): MomentsTapTarget? {
    if (typeId.isBlank()) return null
    // Compare the sentinel as a parsed Uuid so a backend round-trip that re-cases or
    // re-formats the GUID still matches. typeId == tagId is a same-payload string
    // compare, so it needs no such normalisation.
    val sentinel = Uuid.parseOrNull(MOMENT_COMMENT_TAG_SENTINEL)
    return when {
        Uuid.parseOrNull(tagId) == sentinel -> MomentsTapTarget(typeId, openComments = true)
        typeId == tagId -> MomentsTapTarget(typeId, openComments = false)
        else -> null
    }
}

/**
 * The body to display for a chat notification. When real content is shown
 * ([showsRealContent] — the name_content_actions level), always the message itself: the Android
 * displayer stacks multiple per-conversation messages via MessagingStyle, so no count summary is
 * needed. At the redacted levels, collapse to a "$count new messages" summary once more than one
 * message has accumulated (there's no content to stack there anyway).
 */
internal fun notificationBody(
    displayBody: String,
    messageCount: Int,
    showsRealContent: Boolean,
): String =
    if (!showsRealContent && messageCount > 1) "$messageCount new messages" else displayBody

/**
 * Reserved offset so a conversation's group-summary id never collides with a
 * per-message notification id. Shared between the Android displayer (which posts
 * with these ids) and [conversationNotificationIds] (which cancels by them) so
 * the two can never drift.
 */
internal const val SUMMARY_ID_OFFSET = 100_000

/**
 * Derives the (per-message id, group-summary id) pair that a chat conversation's
 * notifications were posted under, so a single conversation can be cancelled
 * without touching any other. Must reproduce exactly what the display path used:
 *  - per-message id = [PushNotificationPayloadOptions.conversationNotificationId]
 *    (the raw, unmasked `typeId.hashCode()`), and
 *  - summary id = [SUMMARY_ID_OFFSET] + the masked hash reduced modulo
 *    (Int.MAX_VALUE - [SUMMARY_ID_OFFSET]) so the offset can't overflow Int (see
 *    RichNotificationDisplayer.postSummaryNotification, which delegates here).
 *
 * Degenerate case: if `conversationId.hashCode() == 0` the display path posts the
 * per-message notification under a random id instead, so a derived cancel would
 * miss it — astronomically rare for a UUID string, not special-cased.
 */
fun conversationNotificationIds(conversationId: String): Pair<Int, Int> {
    val messageId = conversationId.hashCode()
    // Reduce the (non-negative) masked hash into [0, Int.MAX_VALUE - SUMMARY_ID_OFFSET)
    // so the offset can never overflow Int into a negative summary id. Without the
    // modulo, `SUMMARY_ID_OFFSET + maskedHash` wrapped past Int.MAX_VALUE for the ~0.005%
    // of hashes within SUMMARY_ID_OFFSET of the top, producing a negative id.
    val maskedHash = (conversationId.hashCode() and 0x7FFFFFFF) % (Int.MAX_VALUE - SUMMARY_ID_OFFSET)
    val summaryId = SUMMARY_ID_OFFSET + maskedHash
    return messageId to summaryId
}

enum class ClearReason { Opened, Tapped, Read, MarkRead }

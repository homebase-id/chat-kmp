package id.homebase.core.security

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.mail.MailAppHealth
import id.homebase.api.client.mail.MailProvider
import id.homebase.api.client.security.DnsHealth
import id.homebase.api.client.security.RecoveryInfo
import id.homebase.api.client.security.SecurityProvider
import id.homebase.api.client.security.ShardRequest
import id.homebase.api.common.OdinId
import id.homebase.core.ui.screens.email.EmailLostNotice
import id.homebase.core.ui.screens.email.emailPlan
import id.homebase.core.ui.screens.email.notice
import id.homebase.core.ui.screens.nudge.NudgeSnooze
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val CHECK_EVERY = 12.hours

// Not the whole 12 hours: a computer that sleeps stops the delay's clock too.
private val LOOK_EVERY = 1.hours

/** One identity's open problems. [card] is the one shown under the tab, null while [snoozed] by Later. A waiting friend has a snooze of their own. */
data class SecurityHints(
    val identity: OdinId? = null,
    internal val found: Map<SecurityPart, Set<SecurityHint>> = emptyMap(),
    internal val snoozed: Boolean = false,
    internal val friendSnoozed: Boolean = false,
    /** How often each part was answered, which tells a newer answer from an older one. */
    internal val answered: Map<SecurityPart, Int> = emptyMap(),
) {
    val all: Set<SecurityHint> get() = found.values.flatten().toSet()

    val card: SecurityHint? get() = all.filter { it.level == SecurityHintLevel.Card && !(if (it == SecurityHint.FriendWaiting) friendSnoozed else snoozed) }.minOrNull()

    fun at(place: SecurityPlace): Boolean = all.any { it.place == place }

    /** Anything fixed behind Settings; Email has its own icon. */
    val inSettings: Boolean get() = at(SecurityPlace.Security) || at(SecurityPlace.YourDomain)
}

/** Each is asked on its own, so one that fails leaves the others' answers. */
enum class SecurityPart { Recovery, Requests, Domain, Email }

/**
 * Keeps the hints outside the Security page: checks when the app opens or comes back with a check over 12 hours old, and
 * every 12 hours while it stays open. The pages ask through it too, so what they find replaces a hint at once.
 */
class SecurityCheck(
    private val credentials: StateFlow<ApiCredentials?>,
    private val security: SecurityProvider,
    private val mail: MailProvider,
    private val emailSignedIn: suspend () -> Boolean,
    private val clock: Clock,
    scope: CoroutineScope,
) {
    private val snooze = NudgeSnooze("security", clock)
    private val friendSnooze = NudgeSnooze("security_friend", clock)
    // How long a first check waits, null while the app isn't open.
    private val appOpen = MutableStateFlow<Duration?>(null)

    private val _hints = MutableStateFlow(SecurityHints())
    val hints: StateFlow<SecurityHints> = _hints.asStateFlow()

    init {
        scope.launch {
            credentials.map { it?.domain }.distinctUntilChanged().collectLatest { identity ->
                _hints.value = SecurityHints(identity)
                if (identity != null) keepChecking(identity)
            }
        }
    }

    /** The first check waits for [firstCheckAfter], out of the way of what the app loads as it starts. */
    fun onAppOpen(firstCheckAfter: Duration = Duration.ZERO) {
        appOpen.value = firstCheckAfter
    }

    fun onAppClosed() {
        appOpen.value = null
    }

    /** Hides the cards for a week, a waiting friend's only when it is the one put off; the marks stay. */
    fun later() {
        val identity = _hints.value.identity ?: return
        if (_hints.value.card == SecurityHint.FriendWaiting) friendSnooze.remindLater(identity.domainName)
        snooze.remindLater(identity.domainName)
        keep(identity, emptyMap())
    }

    /** With the trusted people's servers asked now; the regular check reads what the server's own monthly one stored. */
    suspend fun recovery(): RecoveryInfo = keeping(SecurityPart.Recovery, { it.hints(clock.now()) }) { security.getRecoveryInfo(live = true) }

    /** What the server knows now without asking the trusted people, such as a password verified a moment ago. */
    suspend fun storedRecovery(): RecoveryInfo = keeping(SecurityPart.Recovery, { it.hints(clock.now()) }) { security.getRecoveryInfo(live = false) }

    suspend fun requests(): List<ShardRequest> = keeping(SecurityPart.Requests, { it.hints() }) { security.getShardRequests() }

    /** [requests] is what still waits after the owner rejected one. */
    fun requestsLeft(identity: OdinId?, requests: List<ShardRequest>) = keep(identity, mapOf(SecurityPart.Requests to requests.hints()))

    suspend fun domain(): DnsHealth = keeping(SecurityPart.Domain, { it.hints() }) { security.getDnsHealth() }

    suspend fun emailHealth(): MailAppHealth = keeping(SecurityPart.Email, { it.hints() }) { mail.getHealth() }

    private suspend fun keepChecking(identity: OdinId) {
        var lastCheck: Instant? = null
        var unanswered = emptySet<SecurityPart>()
        appOpen.collectLatest { firstCheckAfter ->
            if (firstCheckAfter == null) return@collectLatest
            if (lastCheck == null) delay(firstCheckAfter)
            while (true) {
                val due = lastCheck?.let { it + CHECK_EVERY - clock.now() } ?: Duration.ZERO
                val isDue = due <= Duration.ZERO
                val parts = if (isDue) partsToAsk(identity) else unanswered
                if (parts.isEmpty()) {
                    // A week may have passed since Later.
                    keep(identity, emptyMap())
                    delay(minOf(due, LOOK_EVERY))
                } else {
                    unanswered = check(identity, parts)
                    if (isDue && unanswered != parts) lastCheck = clock.now()
                    delay(LOOK_EVERY)
                }
            }
        }
    }

    private suspend fun partsToAsk(identity: OdinId): Set<SecurityPart> {
        if (emailSignedIn()) return SecurityPart.entries.toSet()
        keep(identity, mapOf(SecurityPart.Email to emptySet()))
        return SecurityPart.entries.toSet() - SecurityPart.Email
    }

    /** The parts the server never answered, such as while offline; a refusal is an answer. Each is kept as it arrives: the app may close first. */
    private suspend fun check(identity: OdinId, parts: Set<SecurityPart>): Set<SecurityPart> {
        val before = _hints.value.answered
        return coroutineScope {
            parts.map { part ->
                async {
                    when (val answer = checked(part.name) { hintsOf(part) }) {
                        is Checked.Answer -> null.also { keep(identity, mapOf(part to answer.value), askedAt = before) }
                        is Checked.Failed -> part.takeUnless { answer.refused }
                        Checked.Checking -> part
                    }
                }
            }.awaitAll().filterNotNull().toSet()
        }
    }

    private suspend fun hintsOf(part: SecurityPart): Set<SecurityHint> = when (part) {
        SecurityPart.Recovery -> security.getRecoveryInfo(live = false).hints(clock.now())
        SecurityPart.Requests -> security.getShardRequests().hints()
        SecurityPart.Domain -> security.getDnsHealth().hints()
        SecurityPart.Email -> {
            val status = mail.getStatus()
            // Email that the plan ended isn't broken, and email never set up costs the server lookups for nothing.
            if (!status.activated || status.emailPlan().notice(clock.now()) == EmailLostNotice.Off) emptySet()
            else mail.getHealth().hints()
        }
    }

    private suspend fun <T> keeping(part: SecurityPart, hints: (T) -> Set<SecurityHint>, ask: suspend () -> T): T {
        val identity = credentials.value?.domain
        return ask().also { keep(identity, mapOf(part to hints(it))) }
    }

    // An answer that arrives after an identity switch is dropped, and so is one a page has overtaken since [askedAt].
    private fun keep(identity: OdinId?, answers: Map<SecurityPart, Set<SecurityHint>>, askedAt: Map<SecurityPart, Int>? = null) {
        if (identity == null) return
        val snoozed = snooze.isSnoozed(identity.domainName)
        val friendSnoozed = friendSnooze.isSnoozed(identity.domainName)
        _hints.update { hints ->
            if (hints.identity != identity) return@update hints
            val newest = if (askedAt == null) answers else answers.filterKeys { hints.answered[it] == askedAt[it] }
            hints.copy(
                found = hints.found + newest,
                snoozed = snoozed,
                friendSnoozed = friendSnoozed,
                answered = hints.answered + newest.keys.associateWith { (hints.answered[it] ?: 0) + 1 },
            )
        }
    }
}

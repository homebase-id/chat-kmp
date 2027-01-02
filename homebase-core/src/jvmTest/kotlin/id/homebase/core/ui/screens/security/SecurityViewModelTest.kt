package id.homebase.core.ui.screens.security

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.mail.MailProvider
import id.homebase.api.client.security.SecurityProvider
import id.homebase.api.common.SecureByteArray
import id.homebase.core.security.Checked
import id.homebase.core.security.SecurityCheck
import id.homebase.core.security.SecurityHint
import id.homebase.core.security.orNull
import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.security_reject_failed
import id.homebase.resources.security_server_refused
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SecurityViewModelTest {

    // One thread, as the app's Main is: two rejects never interleave there.
    @BeforeTest
    fun main() = Dispatchers.setMain(Dispatchers.Default.limitedParallelism(1))

    @AfterTest
    fun reset() {
        runBlocking { opened.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
        checking.cancel()
        Dispatchers.resetMain()
    }

    private val opened = mutableListOf<SecurityViewModel>()
    private val asked = mutableListOf<String>()
    private var status = HttpStatusCode.OK
    private var requests = listOf(samsRequest)
    @Volatile private var monthlyReport = true
    @Volatile private var reportGate: CompletableDeferred<Unit>? = null
    private var configured = false
    private var liveFails = false
    @Volatile private var liveGate: CompletableDeferred<Unit>? = null
    @Volatile private var rejectGate: CompletableDeferred<Unit>? = null

    private val checking = CoroutineScope(Dispatchers.Default)
    private lateinit var check: SecurityCheck

    private suspend fun viewModel(): SecurityViewModel {
        val credentials = CredentialsManager().apply { setActiveCredentials(ApiCredentials.create(FRODO, "chat", SecureByteArray(ByteArray(16)))) }
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath.substringAfterLast('/')
            synchronized(asked) { asked += path + request.url.encodedQuery.let { if (it.isEmpty()) "" else "?$it" } }
            respond(
                when (path) {
                    "recovery-info" -> """{ "isConfigured": $configured, "status": {}, "hasRecoveryKeyBeenViewed": true }""".also { if ("live=true" in request.url.encodedQuery) liveGate?.await() }
                    "shard-request-list" -> requests.joinToString(",", "[", "]") { """{ "shardId": "${it.shardId}", "dealer": "sam.dotyou.cloud", "created": ${it.created} }""" }
                    "reject-shard-request" -> "".also { rejectGate?.await() }
                    "monthly-security-health-report-status" -> "$monthlyReport".also { reportGate?.await() }
                    "update-monthly-security-health-report-status" -> "".also { monthlyReport = "true" in request.url.encodedQuery }
                    else -> ""
                },
                if (liveFails && "live=true" in request.url.encodedQuery) HttpStatusCode.Forbidden else status,
            )
        })
        val security = SecurityProvider(client, credentials)
        check = SecurityCheck(credentials.credentialsFlow, security, MailProvider(client, credentials), { false }, Clock.System, checking)
        withTimeout(10.seconds) { check.hints.first { it.identity == FRODO } }
        return SecurityViewModel(security, check, credentials, checking).also {
            opened += it
            it.onAction(SecurityUiAction.Shown)
        }
    }

    private suspend fun SecurityViewModel.until(done: (SecurityUiState) -> Boolean) = withTimeout(10.seconds) { uiState.first(done) }

    @Test
    fun openingThePageShowsTheStoredAnswerAndThenAsksLive() = runBlocking<Unit> {
        val state = viewModel().until { !it.isChecking && it.recovery is Checked.Answer }
        assertEquals(FRODO, state.identity)
        assertEquals(true, state.monthlyReport.orNull())
        assertEquals(listOf("recovery-info?live=false", "recovery-info?live=true"), asked.filter { it.startsWith("recovery-info") })
    }

    @Test
    fun thePageIsWholeBeforeTheLiveCheckAnswers() = runBlocking<Unit> {
        val live = CompletableDeferred<Unit>().also { liveGate = it }
        val viewModel = viewModel()
        assertEquals(true, viewModel.until { it.isLoaded }.isChecking)
        live.complete(Unit)
        viewModel.until { !it.isChecking }
    }

    @Test
    fun anOldVerdictWaitsAMomentForTheLiveOne() = runBlocking<Unit> {
        configured = true
        val live = CompletableDeferred<Unit>().also { liveGate = it }
        val viewModel = viewModel()
        viewModel.until { it.requests is Checked.Answer && it.monthlyReport is Checked.Answer }
        delay(500)
        assertEquals(false, viewModel.uiState.value.isLoaded)
        assertEquals(true, viewModel.until { it.isLoaded }.isChecking, "a slow friend's server doesn't keep the page empty")
        live.complete(Unit)
        viewModel.until { !it.isChecking }
    }

    @Test
    fun aLiveCheckThatFailsAtOnceLeavesTheStoredAnswer() = runBlocking<Unit> {
        configured = true
        liveFails = true
        val state = viewModel().until { !it.isChecking && it.isLoaded }
        assertIs<Checked.Answer<*>>(state.recovery)
        assertEquals(FailureReason.Known(MR.string.security_server_refused), state.failure)
    }

    @Test
    fun aSlowAnswerDoesNotKeepThePageEmpty() = runBlocking<Unit> {
        reportGate = CompletableDeferred()
        val state = viewModel().until { it.isLoaded }
        assertEquals(Checked.Checking, state.monthlyReport)
        assertIs<Checked.Answer<*>>(state.recovery)
    }

    @Test
    fun showingThePageAgainChecksAgain() = runBlocking<Unit> {
        requests = emptyList()
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.requests.orNull()?.isEmpty() == true }
        requests = listOf(samsRequest)
        viewModel.onAction(SecurityUiAction.Shown)
        assertEquals(listOf(samsRequest), viewModel.until { it.requests.orNull()?.isNotEmpty() == true }.requests.orNull())
    }

    @Test
    fun whatWasFixedInTheOwnerConsoleShowsBeforeTheLiveCheckAnswers() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.recovery.orNull()?.isConfigured == false }
        configured = true
        val live = CompletableDeferred<Unit>().also { liveGate = it }
        viewModel.onAction(SecurityUiAction.OwnerConsoleOpened)
        viewModel.onAction(SecurityUiAction.CameBack)
        assertEquals(true, viewModel.until { it.recovery.orNull()?.isConfigured == true }.isChecking)
        live.complete(Unit)
        viewModel.until { !it.isChecking }
    }

    @Test
    fun aRejectFinishesAfterThePageIsClosed() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.requests is Checked.Answer }
        val gate = CompletableDeferred<Unit>().also { rejectGate = it }
        viewModel.onAction(SecurityUiAction.RejectClicked(samsRequest))
        viewModel.viewModelScope.cancel()
        gate.complete(Unit)
        withTimeout(10.seconds) { check.hints.first { SecurityHint.FriendWaiting !in it.all } }
    }

    @Test
    fun aRefusedCheckSaysTheServerDoesNotAllowIt() = runBlocking<Unit> {
        status = HttpStatusCode.Forbidden
        val state = viewModel().until { it.recovery is Checked.Failed && it.requests is Checked.Failed }
        assertEquals(FailureReason.Known(MR.string.security_server_refused), state.failure)
        assertEquals(emptyList(), state.attention(Clock.System.now()))
    }

    @Test
    fun aFailedRecheckKeepsWhatTheServerSaidAndSaysItFailed() = runBlocking<Unit> {
        val viewModel = viewModel()
        val before = viewModel.until { !it.isChecking && it.isLoaded }
        assertEquals(null, before.failure)
        status = HttpStatusCode.Forbidden
        viewModel.onAction(SecurityUiAction.CheckAgainClicked)
        val after = viewModel.until { !it.isChecking && it.failure != null }
        assertEquals(before.copy(recheckFailure = after.failure), after)

        status = HttpStatusCode.OK
        viewModel.onAction(SecurityUiAction.CheckAgainClicked)
        viewModel.until { !it.isChecking && it.failure == null }
    }

    @Test
    fun onlyAReturnFromTheOwnerConsoleChecksAgain() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.recovery is Checked.Answer }
        viewModel.onAction(SecurityUiAction.CameBack)
        assertEquals(1, asked.count { it == "recovery-info?live=true" })
        viewModel.onAction(SecurityUiAction.OwnerConsoleOpened)
        viewModel.onAction(SecurityUiAction.CameBack)
        withTimeout(10.seconds) { while (synchronized(asked) { asked.count { it == "recovery-info?live=true" } } < 2) delay(10) }
    }

    @Test
    fun aRejectedRequestLeavesTheListAndAFailedOneStays() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.requests is Checked.Answer }
        assertEquals(SecurityHint.FriendWaiting, check.hints.value.card, "what the page finds is the hint at once")

        status = HttpStatusCode.Forbidden
        val failed = async(Dispatchers.Unconfined) { viewModel.events.first() }
        viewModel.onAction(SecurityUiAction.RejectClicked(samsRequest))
        val event = assertIs<SecurityUiEvent.Failed>(withTimeout(10.seconds) { failed.await() })
        assertEquals(MR.string.security_reject_failed, event.message)
        val after = viewModel.until { it.rejecting.isEmpty() }
        assertEquals(listOf(samsRequest), after.requests.orNull())

        status = HttpStatusCode.OK
        viewModel.onAction(SecurityUiAction.RejectClicked(samsRequest))
        viewModel.until { it.requests.orNull()?.isEmpty() == true && it.rejecting.isEmpty() }
        withTimeout(10.seconds) { check.hints.first { SecurityHint.FriendWaiting !in it.all } }
    }

    @Test
    fun twoRejectedAtOnceLeaveNoHint() = runBlocking<Unit> {
        requests = listOf(samsRequest, samsRequest.copy(shardId = Uuid.random()))
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.requests is Checked.Answer }
        val gate = CompletableDeferred<Unit>().also { rejectGate = it }
        requests.forEach { viewModel.onAction(SecurityUiAction.RejectClicked(it)) }
        gate.complete(Unit)
        viewModel.until { it.requests.orNull()?.isEmpty() == true && it.rejecting.isEmpty() }
        withTimeout(10.seconds) { check.hints.first { SecurityHint.FriendWaiting !in it.all } }
    }

    @Test
    fun anAnswerFromBeforeAChangeDoesNotUndoIt() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.monthlyReport is Checked.Answer }
        val asks = { synchronized(asked) { asked.count { it == "monthly-security-health-report-status" } } }
        val old = CompletableDeferred<Unit>().also { reportGate = it }
        viewModel.onAction(SecurityUiAction.CheckAgainClicked)
        withTimeout(10.seconds) { while (asks() < 2) delay(10) }

        viewModel.onAction(SecurityUiAction.MonthlyReportChanged(false))
        viewModel.until { it.monthlyReport.orNull() == false && !it.isChangingMonthlyReport }
        old.complete(Unit)
        assertEquals(false, viewModel.until { !it.isChecking }.monthlyReport.orNull())
        assertEquals(3, asks())
    }

    @Test
    fun theMonthlyReportChanges() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.monthlyReport is Checked.Answer }
        viewModel.onAction(SecurityUiAction.MonthlyReportChanged(false))
        viewModel.until { it.monthlyReport.orNull() == false && !it.isChangingMonthlyReport }
        assertEquals("update-monthly-security-health-report-status?enabled=false", asked.last())
    }
}

package id.homebase.core.ui.screens.security

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.security.SecurityProvider
import id.homebase.api.common.SecureByteArray
import id.homebase.core.security.Checked
import id.homebase.core.security.orNull
import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.security_reject_failed
import id.homebase.resources.security_server_refused
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SecurityViewModelTest {

    @BeforeTest
    fun main() = Dispatchers.setMain(Dispatchers.Unconfined)

    @AfterTest
    fun reset() = Dispatchers.resetMain()

    private val asked = mutableListOf<String>()
    private var status = HttpStatusCode.OK

    private suspend fun viewModel(): SecurityViewModel {
        val credentials = CredentialsManager().apply { setActiveCredentials(ApiCredentials.create(FRODO, "chat", SecureByteArray(ByteArray(16)))) }
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath.substringAfterLast('/')
            synchronized(asked) { asked += path + request.url.encodedQuery.let { if (it.isEmpty()) "" else "?$it" } }
            respond(
                when (path) {
                    "recovery-info" -> """{ "isConfigured": false, "status": {}, "hasRecoveryKeyBeenViewed": true }"""
                    "shard-request-list" -> """[{ "shardId": "${samsRequest.shardId}", "dealer": "sam.dotyou.cloud", "created": ${samsRequest.created} }]"""
                    "monthly-security-health-report-status" -> "true"
                    else -> ""
                },
                status,
            )
        })
        return SecurityViewModel(SecurityProvider(client, credentials), credentials)
    }

    private suspend fun SecurityViewModel.until(done: (SecurityUiState) -> Boolean) = withTimeout(10.seconds) { uiState.first(done) }

    @Test
    fun openingThePageAsksLive() = runBlocking<Unit> {
        val state = viewModel().until { !it.isChecking && it.recovery is Checked.Answer }
        assertEquals(FRODO, state.identity)
        assertEquals(true, state.monthlyReport.orNull())
        assertEquals(listOf("recovery-info?live=true"), asked.filter { it.startsWith("recovery-info") })
    }

    @Test
    fun aRefusedCheckSaysTheServerDoesNotAllowIt() = runBlocking<Unit> {
        status = HttpStatusCode.Forbidden
        val state = viewModel().until { it.recovery is Checked.Failed && it.requests is Checked.Failed }
        assertEquals(FailureReason.Known(MR.string.security_server_refused), state.failure)
        assertEquals(emptyList(), state.attention(kotlin.time.Clock.System.now()))
    }

    @Test
    fun onlyAReturnFromTheOwnerConsoleChecksAgain() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.recovery is Checked.Answer }
        viewModel.onAction(SecurityUiAction.CameBack)
        assertEquals(1, asked.count { it.startsWith("recovery-info") })
        viewModel.onAction(SecurityUiAction.OwnerConsoleOpened)
        viewModel.onAction(SecurityUiAction.CameBack)
        withTimeout(10.seconds) { while (synchronized(asked) { asked.count { it.startsWith("recovery-info") } } < 2) kotlinx.coroutines.delay(10) }
    }

    @Test
    fun aRejectedRequestLeavesTheListAndAFailedOneStays() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.until { !it.isChecking && it.requests is Checked.Answer }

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

package id.homebase.core.ui.screens.email

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.CryptoHelper
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.AppSession
import id.homebase.core.config.MINI_APPS
import id.homebase.core.feed.FeedTestEnv
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class EmailPlanRefreshTest {
    private val notInPlan = """{ "tenantMailEnabled": true, "emailAllowed": false }"""
    private val inPlan = """{ "tenantMailEnabled": true, "emailAllowed": true }"""
    private val upgradeUrl = "https://invites.example.com/upgrade?id=test.example.com"
    private val planJson = """{ "hostingProvider": { "displayName": "Raven Hosting", "upgradeUrl": "$upgradeUrl" } }"""

    // Null fails the call.
    @Volatile private var status: String? = notInPlan
    @Volatile private var plan: String? = planJson
    @Volatile private var planCalls = 0
    @Volatile private var planGate: CompletableDeferred<Unit>? = null

    private val EmailOffer.upgradeUrl get() = (this as? EmailOffer.Provider)?.provider?.upgradeUrl

    private val http = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        val body = when {
            path.endsWith("/mail/status") -> status
            path.endsWith("/plan") -> plan.also { planCalls++; planGate?.await() }
            else -> null
        }
        if (body == null) respondError(HttpStatusCode.InternalServerError)
        else respond(
            OdinSystemSerializer.serialize(CryptoHelper.encryptData(body, ByteArray(16) { 1 })),
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
        )
    })

    @BeforeTest
    fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun signedIn(test: suspend (EmailViewModel) -> Unit) = runTest {
        val env = FeedTestEnv(this)
        env.login()
        env.withApp(chatHttp = http, appHttp = http, signedIn = MINI_APPS.map { AppSession(it.app) }) { koin ->
            val viewModel = koin.get<EmailViewModel>()
            try {
                test(viewModel)
            } finally {
                viewModel.viewModelScope.cancel()
                // The app's own work on Main, which would otherwise end on the next test's.
                backgroundScope.coroutineContext.job.children.toList().forEach { it.cancelAndJoin() }
            }
        }
    }

    private suspend fun EmailViewModel.await(what: (EmailUiState) -> Boolean) =
        withContext(Dispatchers.Default) { withTimeout(10_000) { uiState.first(what) } }

    private suspend fun EmailViewModel.act(action: EmailUiAction): EmailUiState {
        onAction(action)
        return await { !it.isCheckingServer }
    }

    @Test
    fun theProviderComesWithTheStatusThatNeedsItAndComingBackWithEmailMovesOn() = signedIn { viewModel ->
        assertEquals(upgradeUrl, viewModel.await { it.serverStatus != null }.offer.upgradeUrl)

        status = inPlan
        val after = viewModel.act(EmailUiAction.CameBack)

        assertEquals(EmailPlan.Included, after.serverStatus.emailPlan())
        assertEquals(upgradeUrl, after.offer.upgradeUrl, "the screen that offered it is still fading out")
        assertEquals(1, planCalls, "asked only while email isn't in the plan")
    }

    @Test
    fun aFailureOnComingBackKeepsTheScreenAndOneOnCheckAgainSaysSo() = signedIn { viewModel ->
        viewModel.await { it.serverStatus != null }

        status = null
        val back = viewModel.act(EmailUiAction.CameBack)
        assertNull(back.statusError)
        assertEquals(EmailPlan.NotIncluded, back.serverStatus.emailPlan())

        assertEquals(EmailError.StatusUnavailable, viewModel.act(EmailUiAction.RefreshStatusClicked).statusError)
    }

    @Test
    fun aPlanThatCantBeReadKeepsTheProviderItHad() = signedIn { viewModel ->
        viewModel.await { it.serverStatus != null }

        plan = null
        assertEquals(upgradeUrl, viewModel.act(EmailUiAction.CameBack).offer.upgradeUrl)
    }

    @Test
    fun aProviderWithNoUpgradePageIsNone() {
        plan = """{ "hostingProvider": { "displayName": "Raven Hosting", "upgradeUrl": null } }"""
        signedIn { viewModel -> assertEquals(EmailOffer.AskHost, viewModel.await { it.serverStatus != null }.offer) }
    }

    @Test
    fun aPlanThatWasNeverReadIsNotTakenForNoProvider() {
        plan = null
        signedIn { viewModel ->
            assertEquals(EmailOffer.Unread, viewModel.await { it.serverStatus != null }.offer)

            plan = planJson
            assertEquals(upgradeUrl, viewModel.act(EmailUiAction.CameBack).offer.upgradeUrl)
        }
    }

    @Test
    fun aSlowPlanDoesNotHoldTheStatusBack() {
        planGate = CompletableDeferred()
        signedIn { viewModel ->
            assertEquals(EmailOffer.Unread, viewModel.await { it.serverStatus != null }.offer)

            planGate?.complete(Unit)
            viewModel.await { it.offer.upgradeUrl == upgradeUrl }
        }
    }

    @Test
    fun anOlderAnswerDoesNotReplaceANewerOne() = signedIn { viewModel ->
        viewModel.await { it.serverStatus != null }

        val gate = CompletableDeferred<Unit>().also { planGate = it }
        viewModel.onAction(EmailUiAction.CameBack)
        withContext(Dispatchers.Default) { withTimeout(10_000) { while (planCalls < 2) delay(5) } }
        status = inPlan
        viewModel.onAction(EmailUiAction.CameBack)
        viewModel.await { it.serverStatus?.emailAllowed == true }

        gate.complete(Unit)
        withContext(Dispatchers.Default) { delay(500) }
        assertEquals(true, viewModel.uiState.value.serverStatus?.emailAllowed)
    }

    @Test
    fun checkAgainSaysWhenThereIsStillNoAnswer() {
        plan = null
        signedIn { viewModel ->
            viewModel.await { it.serverStatus != null }
            for (down in listOf(true, false)) {
                status = notInPlan.takeUnless { down }
                val said = CoroutineScope(Dispatchers.Default).async(start = CoroutineStart.UNDISPATCHED) { viewModel.events.first() }
                viewModel.onAction(EmailUiAction.CheckPlanAgainClicked)
                assertEquals(EmailUiEvent.ServerUnreachable, withContext(Dispatchers.Default) { withTimeout(10_000) { said.await() } })
            }
        }
    }

    @Test
    fun anAnswerClearsTheErrorOfARefreshThatFailedMeanwhile() = signedIn { viewModel ->
        viewModel.await { it.serverStatus != null }

        val gate = CompletableDeferred<Unit>().also { planGate = it }
        viewModel.onAction(EmailUiAction.CameBack)
        withContext(Dispatchers.Default) { withTimeout(10_000) { while (planCalls < 2) delay(5) } }
        status = null
        viewModel.onAction(EmailUiAction.RefreshStatusClicked)
        viewModel.await { it.statusError != null }

        gate.complete(Unit)
        viewModel.await { it.statusError == null }
    }
}

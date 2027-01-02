package id.homebase.core.ui.screens.email

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.mail.DnsLookupRecordStatus
import id.homebase.api.client.mail.MailAppHealth
import id.homebase.api.client.mail.MailAppStatus
import id.homebase.api.client.mail.MailDnsPublishResult
import id.homebase.api.client.mail.MailDnsRecord
import id.homebase.api.client.mail.MailDnssecHealth
import id.homebase.api.client.mail.MailHealthSeverity
import id.homebase.api.client.mail.MailboxStatusResult
import id.homebase.api.client.security.DnssecStatus
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.core.config.EMAIL_APP
import id.homebase.core.test.saveCardShot
import id.homebase.core.test.setTestLocale
import id.homebase.core.ui.screens.email.components.EmailHomeContent
import id.homebase.core.ui.screens.email.components.nameToAdd
import id.homebase.core.ui.screens.email.components.recordsToAdd
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.util.FailureReason
import id.homebase.core.util.OwnerConsolePage
import id.homebase.resources.MR
import id.homebase.resources.security_server_refused
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class EmailRepairTest {

    private fun record(type: String, status: DnsLookupRecordStatus = DnsLookupRecordStatus.Unknown, value: String = "value-$type") =
        MailDnsRecord(type = type, domain = "frodo.example.com", value = value, description = "$type record", status = status)

    private val mxMissing = record("MX", DnsLookupRecordStatus.DomainOrRecordNotFound)
    private val spfWorks = record("TXT", DnsLookupRecordStatus.Success)

    private val broken = MailAppHealth(
        tenantMailEnabled = true, activated = true, severity = MailHealthSeverity.Error,
        records = listOf(mxMissing, spfWorks), brokenRecords = listOf(mxMissing),
    )

    @Test
    fun aRecordTheCheckFoundIsNotToAddAndOneItNeverLookedUpIs() {
        val returned = MailDnsPublishResult(dnsRecordsWritten = false, records = listOf(record("MX"), record("TXT"), record("TLSA")))
        val toAdd = broken.recordsToAdd(returned)
        assertEquals(listOf("MX", "TLSA"), toAdd.map { it.type })
        assertEquals(listOf(DnsLookupRecordStatus.DomainOrRecordNotFound, DnsLookupRecordStatus.Unknown), toAdd.map { it.status })
    }

    @Test
    fun aRecordIsNamedInTheZoneItIsAddedTo() {
        val dkim = record("TXT").copy(name = "s1._domainkey", domain = "s1._domainkey.frodo.example.com")
        val records = listOf(record("MX"), dkim)
        assertEquals(listOf("@", "s1._domainkey"), records.map(broken::nameToAdd))
        val sub = broken.copy(dnssec = MailDnssecHealth(status = DnssecStatus.Inherited, enclosingZone = "example.com"))
        assertEquals(listOf("frodo", "s1._domainkey.frodo"), records.map(sub::nameToAdd))
    }

    @Test
    fun aBrokenRecordTheRepairDidNotReturnStillShows() =
        assertEquals(listOf("MX"), broken.recordsToAdd(MailDnsPublishResult(dnsRecordsWritten = false)).map { it.type })

    private var repairs = 0
    private val opened = mutableListOf<OwnerConsolePage>()

    private fun home(health: MailAppHealth?, repair: MailDnsPublishResult? = null, isRepairing: Boolean = false, repairFailed: Boolean = false, check: ComposeUiTest.() -> Unit) =
        runDesktopComposeUiTest(width = 412, height = 1400) {
            setTestLocale("en-US")
            setContent {
                HomebaseTheme(updatesSystemChrome = false) {
                    EmailHomeContent(
                        status = MailAppStatus(tenantMailEnabled = true, mailboxProvisioned = true, activated = true, primaryEmailAddress = "mail@frodo.example.com"),
                        mailbox = MailboxStatusResult(available = true),
                        onOpenSecrets = {}, onOpenThunderbirdSetup = {}, onRefresh = {}, onOpenMailClient = {}, isRefreshing = false,
                        health = health, isCheckingHealth = false, healthUnavailable = false, onCheckHealth = {}, onCopy = {},
                        isRepairing = isRepairing, repair = repair, onRepair = { repairs++ }, repairFailed = repairFailed, onOpenOwnerConsole = { opened += it },
                    )
                }
            }
            waitForIdle()
            check()
        }

    private fun ComposeUiTest.shot(name: String) = saveCardShot("email-$name")

    private fun ComposeUiTest.repairButton() = onNode(hasText("Repair") and hasClickAction())

    @Test
    fun brokenEmailIsRepairedHereAndNotInTheOwnerConsole() = home(broken) {
        shot("broken")
        onNodeWithText("Open the owner console").assertDoesNotExist()
        repairButton().performClick()
        assertEquals(1, repairs)
    }

    @Test
    fun aFailedRepairLinksToTheOwnerConsole() = home(broken, repairFailed = true) {
        onNodeWithText("Open the owner console").performClick()
        assertEquals(listOf(OwnerConsolePage.Email), opened)
    }

    @Test
    fun emailThatWorksHasNothingToRepair() =
        home(MailAppHealth(tenantMailEnabled = true, activated = true, severity = MailHealthSeverity.Ok)) { repairButton().assertDoesNotExist() }

    @Test
    fun aRepairThatRunsBlocksItselfAndTheCheck() = home(broken, isRepairing = true) {
        onNodeWithText("Repairing…").assertExists()
        onNode(hasText("Repairing…") and hasClickAction()).assertIsNotEnabled()
        onNodeWithText("Check setup again").assertIsNotEnabled()
    }

    @Test
    fun recordsTheServerCouldNotWriteAreShownToAddByHand() =
        home(broken, MailDnsPublishResult(dnsRecordsWritten = false, records = listOf(record("MX"), record("TXT"), record("TLSA")), relayError = "Domain refused")) {
            shot("by-hand")
            onNodeWithText("Add these records where it is managed", substring = true).assertExists()
            onNodeWithText("value-MX").assertExists()
            onNodeWithText("value-TLSA").assertExists()
            onNodeWithText("value-TXT").assertDoesNotExist()
            onNodeWithText("Outbound sending couldn't be set up: Domain refused").assertExists()
        }

    @Test
    fun publishedRecordsSaySo() = home(broken, MailDnsPublishResult(dnsRecordsWritten = true)) {
        onNodeWithText("The records are published", substring = true).assertExists()
    }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Volatile private var healthGate: CompletableDeferred<Unit>? = null
    @Volatile private var publish: String? = """{ "dnsRecordsWritten": true, "records": [] }"""

    private val http = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        val body = when {
            path.endsWith("/mail/status") -> """{ "tenantMailEnabled": true, "emailAllowed": true }"""
            path.endsWith("/mail/owner/publish-dns-records") -> publish
            path.endsWith("/mail/health") -> healthGate?.await().let { """{ "tenantMailEnabled": true, "activated": true, "severity": "error" }""" }
            else -> "{}"
        }
        if (body == null) respondError(HttpStatusCode.Forbidden)
        else respond(OdinSystemSerializer.serialize(CryptoHelper.encryptData(body, ByteArray(16) { 1 })), headers = headersOf(HttpHeaders.ContentType, "application/json"))
    })

    private fun signedIn(test: suspend (EmailViewModel) -> Unit) = emailViewModelTest(
        http,
        signIn = { sessions ->
            val secret = Base64.encode(ByteArray(16) { 1 })
            sessions.single { it.app == EMAIL_APP }.show(
                AppSignIns(OdinId("test.example.com"), mapOf(EMAIL_APP.slug.lowercase() to AppSignIn("mail-token", secret, secret))),
            )
        },
    ) { viewModel ->
        viewModel.await { it.serverStatus != null }
        test(viewModel)
    }

    @Test
    fun theOutcomeStaysUntilTheNextCheckGradesIt() = signedIn { viewModel ->
        viewModel.onAction(EmailUiAction.RepairClicked)
        assertEquals(true, viewModel.await { it.repair != null }.repair?.dnsRecordsWritten)

        viewModel.onAction(EmailUiAction.CheckHealthClicked)
        assertNull(viewModel.await { it.health != null && !it.isCheckingHealth }.repair)
    }

    @Test
    fun aCheckFromBeforeTheRepairLeavesItsOutcome() {
        publish = """{ "dnsRecordsWritten": true, "records": [], "relayError": "refused" }"""
        val slow = CompletableDeferred<Unit>().also { healthGate = it }
        signedIn { viewModel ->
            viewModel.onAction(EmailUiAction.CheckHealthClicked)
            viewModel.onAction(EmailUiAction.RepairClicked)
            viewModel.await { it.repair != null }
            slow.complete(Unit)
            assertEquals("refused", viewModel.await { it.health != null && !it.isCheckingHealth }.repair?.relayError)

            viewModel.onAction(EmailUiAction.HomeShown)
            assertNull(viewModel.await { it.repair == null && !it.isCheckingHealth }.repair, "the answer from before it isn't reused")
        }
    }

    @Test
    fun comingBackAfterARepairChecksAgain() = signedIn { viewModel ->
        viewModel.onAction(EmailUiAction.HomeShown)
        viewModel.await { it.health != null && !it.isCheckingHealth }
        viewModel.onAction(EmailUiAction.RepairClicked)
        viewModel.await { it.repair != null }
        viewModel.onAction(EmailUiAction.HomeShown)
        assertNull(viewModel.await { it.repair == null && !it.isCheckingHealth }.repair)
    }

    @Test
    fun recordsToAddByHandStayThroughACheck() {
        publish = """{ "dnsRecordsWritten": false, "records": [{ "type": "MX", "domain": "a", "value": "b" }], "relayError": "refused" }"""
        signedIn { viewModel ->
            viewModel.onAction(EmailUiAction.RepairClicked)
            viewModel.await { it.repair != null }
            viewModel.onAction(EmailUiAction.CheckHealthClicked)
            val repair = viewModel.await { it.health != null && !it.isCheckingHealth }.repair
            assertEquals(listOf("MX"), repair?.records?.map { it.type })
            assertNull(repair?.relayError)
        }
    }

    @Test
    fun aRefusedRepairSaysWhyAndCanRunAgain() {
        publish = null
        signedIn { viewModel ->
            coroutineScope {
                val failed = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { viewModel.events.filterIsInstance<EmailUiEvent.RepairFailed>().first() }
                viewModel.onAction(EmailUiAction.RepairClicked)
                assertEquals(FailureReason.Known(MR.string.security_server_refused), withContext(Dispatchers.Default) { withTimeout(10_000) { failed.await() } }.reason)
                assertEquals(true, viewModel.await { !it.isRepairing }.repairFailed)
            }
        }
    }
}

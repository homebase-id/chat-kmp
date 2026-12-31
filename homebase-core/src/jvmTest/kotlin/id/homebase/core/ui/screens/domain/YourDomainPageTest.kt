package id.homebase.core.ui.screens.domain

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.mail.DnsLookupRecordStatus
import id.homebase.api.client.mail.MailDnsRecord
import id.homebase.api.client.security.DnsHealth
import id.homebase.api.client.security.DnssecHealth
import id.homebase.api.client.security.DnssecStatus
import id.homebase.api.client.security.DsRecord
import id.homebase.api.client.security.OptionalDnsRecord
import id.homebase.api.client.security.OptionalDnsRecordStatus
import id.homebase.core.security.Checked
import id.homebase.core.security.hints
import id.homebase.core.test.saveCardShot
import id.homebase.core.test.setTestLocale
import id.homebase.core.ui.screens.email.components.nameInZone
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.util.FailureReason
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class YourDomainPageTest {

    private fun record(type: String, name: String = "", works: Boolean = true) = MailDnsRecord(
        type = type,
        name = name,
        domain = if (name.isEmpty()) "frodo.example.com" else "$name.frodo.example.com",
        value = "value-$type",
        status = if (works) DnsLookupRecordStatus.Success else DnsLookupRecordStatus.DomainOrRecordNotFound,
    )

    private val secure = DnssecHealth(DnssecStatus.Secure, needsAttention = false, breaksResolution = false)
    private val ds = DsRecord(12345, 13, 2, "ABCD")

    private fun dns(vararg records: MailDnsRecord, dnssec: DnssecHealth = secure, valid: Boolean = true) =
        DnsHealth(records = records.toList(), recordsAreValid = valid, dnssec = dnssec)

    private val copied = mutableListOf<String>()

    private fun page(state: YourDomainUiState, onCheckAgain: () -> Unit = {}, check: ComposeUiTest.() -> Unit) =
        runDesktopComposeUiTest(width = 412, height = 1100) {
            setTestLocale("en-US")
            setContent {
                HomebaseTheme(updatesSystemChrome = false) { YourDomainUi(state, onCheckAgain, onCopy = { copied += it }, onBackClick = {}) }
            }
            waitForIdle()
            check()
        }

    private fun ComposeUiTest.shot(name: String) = saveCardShot("domain-$name")

    @Test
    fun aDomainOnHomebasesServersIsJudgedByThem() {
        assertEquals(DnsVerdict.HomebaseServers, dns(record("NS"), record("A"), record("CNAME", "file")).verdict)
        assertEquals(DnsVerdict.HomebaseServersIncomplete, dns(record("NS"), record("A", works = false)).verdict)
    }

    @Test
    fun aDomainHostedElsewhereIsJudgedByTheServerAsItsHintIs() {
        assertEquals(DnsVerdict.Correct, dns(record("NS", works = false), record("A"), record("CNAME", "file")).verdict)
        assertEquals(DnsVerdict.Broken, dns(record("NS", works = false), record("A"), record("CNAME", "file", works = false), valid = false).verdict)
    }

    @Test
    fun anAliasStandsInForTheARecordOnlyWhenItIsTheOneInUse() {
        assertEquals(listOf("ALIAS"), dns(record("A", works = false), record("ALIAS")).requiredRecords.map { it.type })
        assertEquals(listOf("A"), dns(record("A"), record("ALIAS")).requiredRecords.map { it.type })
        assertEquals(listOf("A"), dns(record("A", works = false), record("ALIAS", works = false)).brokenRecords.map { it.type })
    }

    @Test
    fun aBrokenRecordShowsWhatToPublish() {
        val dns = dns(record("A"), record("CNAME", "file", works = false), valid = false).copy(
            optionalRecords = listOf(OptionalDnsRecord("www.frodo.example.com", OptionalDnsRecordStatus.NotSet)),
        )
        page(YourDomainUiState(Checked.Answer(dns))) {
            shot("broken")
            onNodeWithText("Some of your DNS records are missing or wrong", substring = true).assertExists()
            onNodeWithText("CNAME record at file.frodo.example.com").assertExists()
            onNodeWithText("Not found").assertExists()
            onNodeWithText("A record at frodo.example.com").assertExists()
            onNodeWithText("www.frodo.example.com is optional and not set. That's fine.").assertExists()
            onAllNodesWithContentDescription("Copy value").onFirst().performClick()
            assertEquals(listOf("value-CNAME"), copied)
        }
    }

    @Test
    fun aSubdomainsRecordIsNamedInTheZoneItIsAddedTo() {
        val own = dns(record("A"), record("CNAME", "file"))
        assertEquals(listOf("@", "file"), own.records.map { it.nameInZone(own.zone) })
        val sub = own.copy(dnssec = secure.copy(status = DnssecStatus.Inherited, enclosingZone = "example.com"))
        assertEquals(listOf("frodo", "file.frodo"), sub.records.map { it.nameInZone(sub.zone) })
        val unknown = own.copy(dnssec = secure.copy(status = DnssecStatus.Inherited, enclosingZone = ""))
        assertEquals(listOf("frodo.example.com", "file.frodo.example.com"), unknown.records.map { it.nameInZone(unknown.zone) })
    }

    @Test
    fun recordsNobodyAnsweredForAreNotToFix() {
        val unanswered = listOf("NS", "A").map { record(it).copy(status = DnsLookupRecordStatus.NoAuthoritativeNameServer) }
        val dns = dns(*unanswered.toTypedArray(), valid = false)
        assertEquals(emptySet(), dns.hints())
        page(YourDomainUiState(Checked.Answer(dns))) {
            onNodeWithText("couldn't be looked up right now", substring = true).assertExists()
            onNodeWithText("A record at frodo.example.com").assertDoesNotExist()
        }
    }

    @Test
    fun aRecordTooManySaysWhatToRemove() {
        for ((status, text) in listOf(
            DnsLookupRecordStatus.MultipleRecordsNotSupported to "Keep only this value",
            DnsLookupRecordStatus.AaaaRecordsNotSupported to "There is an AAAA record too",
        )) page(YourDomainUiState(Checked.Answer(dns(record("A").copy(status = status), valid = false)))) {
            onNodeWithText(text, substring = true).assertExists()
        }
    }

    private fun dnssecSays(dnssec: DnssecHealth, text: String, name: String? = null, more: ComposeUiTest.() -> Unit = {}) =
        page(YourDomainUiState(Checked.Answer(dns(record("A"), dnssec = dnssec)))) {
            name?.let { shot(it) }
            onNodeWithText(text, substring = true).assertExists()
            more()
        }

    @Test
    fun everyDnssecStateSaysWhatToDo() {
        fun state(status: DnssecStatus, breaks: Boolean = false) =
            DnssecHealth(status, enclosingZone = "example.com".takeIf { status == DnssecStatus.Inherited }, needsAttention = true, breaksResolution = breaks, dsToPublish = listOf(ds))
        dnssecSays(secure, "unbroken chain of trust")
        dnssecSays(state(DnssecStatus.Inherited), "Set for example.com")
        dnssecSays(state(DnssecStatus.Inherited).copy(enclosingZoneStatus = DnssecStatus.Secure), "Set for example.com")
        dnssecSays(state(DnssecStatus.Inherited).copy(enclosingZoneStatus = DnssecStatus.DsMissing), "isn't complete. This is on our side")
        dnssecSays(state(DnssecStatus.Inherited, breaks = true), "is broken")
        dnssecSays(state(DnssecStatus.ZoneUnsigned), "Turn on zone signing")
        dnssecSays(state(DnssecStatus.ParentUnsigned), "but example.com above it isn't") { onNodeWithText("12345 13 2 ABCD").assertExists() }
        dnssecSays(state(DnssecStatus.DsMissing), "Add this DS record") { onNodeWithText("12345 13 2 ABCD").assertExists() }
        dnssecSays(state(DnssecStatus.DsMismatch, breaks = true).copy(parentDsRecords = listOf(DsRecord(1, 8, 2, "EF"))), "doesn't match its keys", "mismatch") {
            onNodeWithText("12345 13 2 ABCD").assertExists()
            onNodeWithText("1 8 2 EF").assertExists()
        }
        dnssecSays(state(DnssecStatus.Inherited).copy(enclosingZone = ""), "couldn't be checked right now")
        dnssecSays(state(DnssecStatus.ZoneUnsigned).copy(lookupFailed = true), "couldn't be checked right now")
    }

    @Test
    fun aFailedCheckSaysSoAndNeverLooksHealthy() {
        var asked = 0
        page(YourDomainUiState(Checked.Failed(FailureReason.Quoted("Server says no."))), onCheckAgain = { asked++ }) {
            onNodeWithText("Couldn't check your domain. Server says no.").assertExists()
            onNodeWithText("DNS", substring = false).assertDoesNotExist()
            onNodeWithTag("yourDomainCheckAgain").performClick()
            assertEquals(1, asked)
        }
    }

    @Test
    fun aFailedRecheckLeavesTheRecordsToCopy() {
        val broken = dns(record("A"), record("CNAME", "file", works = false), valid = false)
        page(YourDomainUiState(Checked.Answer(broken), recheckFailure = FailureReason.Quoted("No answer."))) {
            onNodeWithText("Couldn't check your domain. No answer.").assertExists()
            onNodeWithText("CNAME record at file.frodo.example.com").assertExists()
        }
    }

    @Test
    fun checkingBlocksASecondCheck() = page(YourDomainUiState(Checked.Answer(dns(record("A"))), isChecking = true)) {
        onNodeWithText("Checking…").assertExists()
        onNodeWithTag("yourDomainCheckAgain").assertIsNotEnabled()
    }
}

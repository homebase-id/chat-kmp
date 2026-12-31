package id.homebase.api.client.security

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.mail.DnsLookupRecordStatus
import id.homebase.api.client.mail.MailDnsPublishResult
import id.homebase.api.client.mail.MailProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The replies are written by hand to match what odin-core serializes: a misspelt field would otherwise stay silent. */
class SecurityProviderTest {

    private val requests = mutableListOf<HttpRequestData>()
    private val secret = ByteArray(16)

    private suspend fun credentials(token: String) = CredentialsManager().apply {
        setActiveCredentials(ApiCredentials.create(OdinId("frodo.dotyou.cloud"), token, SecureByteArray(secret)))
    }

    private fun client(reply: String, status: HttpStatusCode) =
        HttpClient(MockEngine { request -> requests += request; respond(reply, status) })

    private suspend fun provider(reply: String = "", status: HttpStatusCode = HttpStatusCode.OK) =
        SecurityProvider(client(reply, status), credentials("chat-token"))

    private fun recovery(risk: String = "null", extra: String = "") = """
        {
          "isConfigured": ${risk != "null"},
          "configurationUpdated": 1764000000000,
          "email": "frodo@example.com",
          "emailLastVerified": 1764000000001,
          "usesAutomaticRecovery": true,
          "status": { "passwordLastVerified": 1764000000002, "recoveryKeyLastVerified": 0 },
          "recoveryRisk": $risk,
          $extra
          "hasRecoveryKeyBeenViewed": true
        }
    """.trimIndent()

    @Test
    fun theRecoveryInfoParses() = runTest {
        val risk = """
            {
              "isRecoverable": true, "validShardCount": 2, "minRequired": 2, "riskLevel": "moderate",
              "players": [{
                "player": { "odinId": "sam.dotyou.cloud", "type": "delegate" },
                "isValid": true, "trustLevel": "high", "isMissing": false, "isConnected": false,
                "shardId": "3f1b6d4e-8a02-4c77-9e51-2b90ad63c8f1"
              }],
              "healthLastChecked": 1764000000003
            }
        """.trimIndent()
        val info = provider(recovery(risk, """"dealNeedsDealing": true,""")).getRecoveryInfo(live = false)

        assertTrue(info.isConfigured)
        assertEquals("frodo@example.com", info.email)
        assertEquals(1764000000001, info.emailLastVerified)
        assertTrue(info.usesAutomaticRecovery)
        assertEquals(VerificationStatus(1764000000002, 0), info.status)
        assertTrue(info.hasRecoveryKeyBeenViewed)
        assertTrue(info.dealNeedsDealing)
        val expected = RecoveryRisk(
            isRecoverable = true, validShardCount = 2, minRequired = 2, riskLevel = RecoveryRiskLevel.Moderate,
            players = listOf(TrustedPerson(ShardPlayer(OdinId("sam.dotyou.cloud")), isValid = true, isMissing = false, isConnected = false)),
            healthLastChecked = 1764000000003,
        )
        assertEquals(expected, info.recoveryRisk)
    }

    @Test
    fun recoveryNeverSetUpHasNoRisk() = runTest {
        val info = provider(recovery()).getRecoveryInfo(live = false)
        assertFalse(info.isConfigured)
        assertNull(info.recoveryRisk)
        assertFalse(info.dealNeedsDealing)
    }

    @Test
    fun aReplyWithoutItsVerdictFailsRatherThanReadingAsHealthy() = runTest {
        assertFails { provider(recovery("""{ "riskLevel": "low" }""")).getRecoveryInfo(live = false) }
        assertFails { provider("""{ "records": [], "dnssec": { "needsAttention": false, "breaksResolution": false } }""").getDnsHealth() }
        assertFails { provider("""{ "recordsAreValid": true, "dnssec": { "status": "secure" } }""").getDnsHealth() }
    }

    @Test
    fun onlyALiveReadAsksTheTrustedPeople() = runTest {
        val provider = provider(recovery())
        provider.getRecoveryInfo(live = false)
        provider.getRecoveryInfo(live = true)
        assertEquals(listOf("false", "true"), requests.map { it.url.parameters["live"] })
        assertEquals("/api/v2/security/recovery/recovery-info", requests.first().url.encodedPath)
        assertEquals("Bearer chat-token", requests.first().headers["Authorization"])
        assertNull(requests.first().url.parameters["ss"])
    }

    @Test
    fun theMonthlyReportIsReadAndChanged() = runTest {
        assertTrue(provider("true").isMonthlyReportOn())
        assertFalse(provider("false").isMonthlyReportOn())
        provider().setMonthlyReport(on = true)
        assertEquals("true", requests.last().url.parameters["enabled"])
        assertEquals("/api/v2/security/recovery/update-monthly-security-health-report-status", requests.last().url.encodedPath)
    }

    @Test
    fun aRequestToHelpIsListedAndRejectedByItsShard() = runTest {
        val list = """[{ "shardId": "3f1b6d4e-8a02-4c77-9e51-2b90ad63c8f1", "dealer": "sam.dotyou.cloud", "created": 1764000000000, "recoveryPublicKeyJwk": null }]"""
        val provider = provider(list)
        val request = provider.getShardRequests().single()
        assertEquals(OdinId("sam.dotyou.cloud"), request.dealer)
        assertEquals(1764000000000, request.created)

        provider.rejectShardRequest(request)
        val body = CryptoHelper.decryptContentAsString(requests.last().body.toByteArray().decodeToString(), secret)
        assertEquals("""{"odinId":"sam.dotyou.cloud","shardId":"3f1b6d4e-8a02-4c77-9e51-2b90ad63c8f1"}""", body)
        assertEquals("/api/v2/security/recovery/reject-shard-request", requests.last().url.encodedPath)
    }

    @Test
    fun theDeletionDateIsNullUntilOneIsScheduled() = runTest {
        assertNull(provider("""{ "plannedDeletionDate": null, "planId": "free" }""").getAccountStatus().plannedDeletionDate)
        assertEquals(1764000000000, provider("""{ "plannedDeletionDate": 1764000000000, "planId": "free" }""").getAccountStatus().plannedDeletionDate)
    }

    @Test
    fun theDnsStatusParses() = runTest {
        val dns = provider(
            """
            {
              "records": [
                { "type": "A", "name": "", "domain": "frodo.dotyou.cloud", "value": "127.0.0.1", "altValue": "", "description": "Your identity", "status": "success" },
                { "type": "CNAME", "name": "file", "domain": "file.frodo.dotyou.cloud", "value": "frodo.dotyou.cloud", "status": "domainOrRecordNotFound" }
              ],
              "mailRecords": [{ "type": "MX", "domain": "frodo.dotyou.cloud", "value": "10 mail.example.com", "status": "incorrectValue" }],
              "recordsAreValid": false,
              "tenantMailEnabled": true,
              "optionalRecords": [{ "name": "www", "domain": "www.frodo.dotyou.cloud", "status": "pointsElsewhere", "found": ["10.0.0.1"] }],
              "dnssec": {
                "status": "dsMismatch", "enclosingZone": "", "enclosingZoneStatus": null, "lookupFailed": false,
                "needsAttention": true, "breaksResolution": true,
                "dsToPublish": [{ "keyTag": 12345, "algorithm": 13, "digestType": 2, "digest": "ABCD" }],
                "parentDsRecords": [{ "keyTag": 1, "algorithm": 8, "digestType": 2, "digest": "EF01" }],
                "parentZoneSigned": true
              },
              "relay": { "status": "notApplicable", "problems": [] }
            }
            """.trimIndent(),
        ).getDnsHealth()

        assertEquals(listOf(DnsLookupRecordStatus.Success, DnsLookupRecordStatus.DomainOrRecordNotFound), dns.records.map { it.status })
        assertEquals(DnsLookupRecordStatus.IncorrectValue, dns.mailRecords.single().status)
        assertFalse(dns.recordsAreValid)
        assertEquals(OptionalDnsRecordStatus.PointsElsewhere, dns.optionalRecords.single().status)
        assertEquals(DnssecStatus.DsMismatch, dns.dnssec.status)
        assertTrue(dns.dnssec.needsAttention && dns.dnssec.breaksResolution)
        assertEquals("12345 13 2 ABCD", dns.dnssec.dsToPublish.single().text)
        assertEquals("1 8 2 EF01", dns.dnssec.parentDsRecords.single().text)
    }

    @Test
    fun aServerThatDoesNotLetTheAppInFailsTheCall() = runTest {
        assertFailsWith<ForbiddenException> { provider(status = HttpStatusCode.Forbidden).getRecoveryInfo(live = false) }
        assertFailsWith<ForbiddenException> { provider(status = HttpStatusCode.Forbidden).getDnsHealth() }
    }

    @Test
    fun theEmailRecordsAreRepairedOnEmailsOwnToken() = runTest {
        val reply = """{ "dnsRecordsWritten": false, "records": [{ "type": "MX", "domain": "frodo.dotyou.cloud", "value": "10 mail.example.com", "status": "unknown" }], "relayError": "Domain refused" }"""
        val mail = MailProvider(client(reply, HttpStatusCode.OK), credentials("email-token"), statusCredentials = credentials("chat-token"))
        val result = mail.publishDnsRecords()

        assertEquals("Bearer email-token", requests.single().headers["Authorization"])
        assertEquals("/api/v2/mail/owner/publish-dns-records", requests.single().url.encodedPath)
        assertFalse(result.dnsRecordsWritten)
        assertEquals("MX", result.records.single().type)
        assertEquals("Domain refused", result.relayError)
        assertNull(OdinSystemSerializer.deserialize<MailDnsPublishResult>("""{ "dnsRecordsWritten": true }""").relayError)
    }
}

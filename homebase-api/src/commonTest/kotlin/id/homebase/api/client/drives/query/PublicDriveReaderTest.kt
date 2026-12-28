package id.homebase.api.client.drives.query

import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.NetworkException
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.util.network.UnresolvedAddressException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest

class PublicDriveReaderTest {
    private val owner = OdinId("frodo.dotyou.cloud")
    private val drive = Uuid.parse("dcec9b13-c1de-5150-16a3-bc0f92cfa345")
    private val file = Uuid.parse("30c97a19-b061-9200-46f9-8e10bde9e57a")
    private val seen = mutableListOf<String>()
    private var signedIn = false

    private fun reader(status: HttpStatusCode = HttpStatusCode.OK, answer: String): PublicDriveReader {
        val client = HttpClient(MockEngine { request ->
            seen += "${request.method.value} ${request.url} ${request.body.toByteArray().decodeToString()}".trim()
            signedIn = signedIn || request.headers.contains(HttpHeaders.Authorization) || request.headers.contains(HttpHeaders.Cookie)
            respond(answer, status)
        })
        return reader(client)
    }

    private fun reader(client: HttpClient) = CredentialsManager().let { PublicDriveReader(client, it, DriveQueryProvider(client, it)) }

    @Test
    fun itListsTheDrivesTheServerShowsAnyone() = runTest {
        val reader = reader(answer = """{"totalPages":1,"results":[{"targetDrive":{"alias":"dcec9b13c1de515016a3bc0f92cfa345","type":"8f448716e34cedf9014145e043ca6612"},"name":""}]}""")

        assertEquals(listOf(drive), reader.driveIds(owner, Uuid.parse("8f448716-e34c-edf9-0141-45e043ca6612")))

        assertEquals(listOf("GET https://frodo.dotyou.cloud/api/v2/drives?type=8f448716-e34c-edf9-0141-45e043ca6612"), seen)
        assertEquals(false, signedIn)
    }

    @Test
    fun itReadsPublicFilesWithoutASecret() = runTest {
        val reader = reader(
            answer = """{"cursorState":"next","hasMoreRows":true,"searchResults":[{"fileId":"$file","driveId":"$drive","fileState":"active","fileSystemType":"standard",
                "sharedSecretEncryptedKeyHeader":{"encryptionVersion":1,"type":"aes","iv":"AAAAAAAAAAAAAAAAAAAAAA==","encryptedAesKey":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"},
                "fileMetadata":{"created":1,"updated":1,"isEncrypted":false,"appData":{"fileType":101,"content":"{}"}}}]}""",
        )

        val page = reader.queryBatch(owner, drive, QueryBatchRequest(FileQueryParams(fileType = listOf(101)), QueryBatchResultOptionsRequest(maxRecords = 5)))

        assertEquals(file, page.searchResults.single().fileId)
        assertEquals("{}", page.searchResults.single().fileMetadata.appData.content)
        assertEquals("next", page.cursorState)
        assertTrue(page.hasMoreRows)
        assertContains(seen.single(), "POST https://frodo.dotyou.cloud/api/v2/drives/$drive/files/query-batch")
        assertContains(seen.single(), "101")
        assertEquals(false, signedIn)
    }

    @Test
    fun aRefusalIsAFailureNotAnEmptyAnswer() = runTest {
        assertFailsWith<ForbiddenException> { reader(HttpStatusCode.Forbidden, "").payloadText(owner, drive, file, PayloadDescriptor(key = "dflt_key", lastModified = 42)) }
    }

    @Test
    fun aDriveTheServerDoesNotShowEveryoneIsAFailureNotAnEmptyDrive() = runTest {
        val request = QueryBatchRequest(FileQueryParams(fileType = listOf(101)), QueryBatchResultOptionsRequest(maxRecords = 5))

        assertFailsWith<IllegalStateException> { reader(answer = """{"invalidDrive":true}""").queryBatch(owner, drive, request) }
    }

    // How web reports a blocked or dropped request; the parameter's type keeps coroutines on the JVM from copying it.
    private class FetchError(offline: UnresolvedAddressException) : Error("Fail to fetch", offline)

    @Test
    fun aFetchThatFailsWithAnErrorIsANetworkFailure() = runTest {
        val client = HttpClient(MockEngine { throw FetchError(UnresolvedAddressException()) })

        assertFailsWith<NetworkException> { reader(client).payloadText(owner, drive, file, PayloadDescriptor(key = "dflt_key", lastModified = 42)) }
    }
}

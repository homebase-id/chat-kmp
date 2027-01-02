package id.homebase.api.client.identity

import id.homebase.api.client.ServerException
import id.homebase.api.client.auth.CredentialsManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class PublicWebsiteReaderTest {
    private fun reader(status: HttpStatusCode) = PublicWebsiteReader(HttpClient(MockEngine { respond("text", status) }), CredentialsManager())

    @Test
    fun onlyAFileThatIsNotThereIsNull() = runTest {
        val url = "https://frodo.test/file.json"
        assertEquals("text", reader(HttpStatusCode.OK).text(url))
        assertNull(reader(HttpStatusCode.NotFound).text(url))
        assertEquals(503, assertFailsWith<ServerException> { reader(HttpStatusCode.ServiceUnavailable).text(url) }.status)
    }
}

package id.homebase.api.reporting

import id.homebase.api.common.OdinId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReportingUrlProviderTest {

    @Test
    fun usesTheAuthorsConfiguredReportingUrl() = runTest {
        val provider = providerReturning(""" {"url":"https://example.org/abuse"} """)
        assertEquals("https://example.org/abuse", provider.reportUrlFor(OdinId("frodo.baggins.me")))
    }

    @Test
    fun requestsTheAuthorsOwnHost() = runTest {
        var requested: String? = null
        val engine = MockEngine { request ->
            requested = request.url.toString()
            respond(
                content = """{"url":"https://example.org/abuse"}""",
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }
        ReportingUrlProvider(HttpClient(engine)).reportUrlFor(OdinId("frodo.baggins.me"))
        assertEquals("https://frodo.baggins.me/config/reporting", requested)
    }

    @Test
    fun fallsBackWhenTheIdentityHasNoReportingConfig() = runTest {
        val provider = ReportingUrlProvider(
            HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }),
        )
        assertEquals(
            ReportingUrlProvider.DEFAULT_REPORT_URL,
            provider.reportUrlFor(OdinId("frodo.baggins.me")),
        )
    }

    @Test
    fun fallsBackOnMalformedOrEmptyBody() = runTest {
        assertEquals(
            ReportingUrlProvider.DEFAULT_REPORT_URL,
            providerReturning("not json at all").reportUrlFor(OdinId("frodo.baggins.me")),
        )
        assertEquals(
            ReportingUrlProvider.DEFAULT_REPORT_URL,
            providerReturning("""{"url":""}""").reportUrlFor(OdinId("frodo.baggins.me")),
        )
        assertEquals(
            ReportingUrlProvider.DEFAULT_REPORT_URL,
            providerReturning("{}").reportUrlFor(OdinId("frodo.baggins.me")),
        )
    }

    @Test
    fun aPublishedUrlThatIsNotAbsoluteHttpsIsNotOpened() = runTest {
        listOf("your-na-report-content-url-here", "javascript:alert(1)", "http://example.org/abuse").forEach { published ->
            assertNull(providerReturning("{\"url\":\"$published\"}").reportUrlFor(OdinId("frodo.baggins.me")), published)
        }
    }

    @Test
    fun fallsBackWhenTheHostIsUnreachable() = runTest {
        val provider = ReportingUrlProvider(
            HttpClient(MockEngine { throw kotlinx.io.IOException("offline") }),
        )
        assertEquals(
            ReportingUrlProvider.DEFAULT_REPORT_URL,
            provider.reportUrlFor(OdinId("frodo.baggins.me")),
        )
    }

    private fun providerReturning(body: String) = ReportingUrlProvider(
        HttpClient(
            MockEngine {
                respond(
                    content = body,
                    headers = headersOf(
                        HttpHeaders.ContentType,
                        ContentType.Application.Json.toString(),
                    ),
                )
            },
        ),
    )
}

package id.homebase.api.client.profile

import id.homebase.api.TestTempDirs
import id.homebase.api.common.OdinId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class PublicProfileNameTest {

    private fun profileServing(json: String) = PublicProfileProviderCached(
        httpClient = HttpClient(MockEngine { respond(json, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json")) }),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        fileOperationsProvider = FakeFileOperationsProvider(TestTempDirs.create("hb-public-profile-name")),
    )

    private fun nameServedBy(json: String): String? = runBlocking {
        profileServing(json).getPublicProfile(OdinId("gustaf.lansner.id.pub"))?.displayName()
    }

    // Some identities publish nothing but a name.
    @Test
    fun aCardWithOnlyANameIsNamed() = assertEquals("Gustaf Lansner", nameServedBy("""{"name":"Gustaf Lansner"}"""))

    @Test
    fun aCardWithoutANameFallsBackToItsParts() =
        assertEquals("Gustaf Lansner", nameServedBy("""{"givenName":"Gustaf","familyName":"Lansner"}"""))

    @Test
    fun aCardWithNoNameAtAllIsUnnamed() = assertEquals(null, nameServedBy("""{"bio":"hi"}"""))
}

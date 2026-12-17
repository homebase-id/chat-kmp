package id.homebase.api.client.storage

import id.homebase.api.client.auth.CredentialsManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StorageQuotaTest {
    private val quota = StorageQuota(
        StorageUsageProvider(HttpClient(MockEngine { error("not signed in, so never asked") }), CredentialsManager()),
    )

    @Test
    fun signingOutLeavesNoPlanForTheNextIdentity() = runTest {
        quota.reportStorageFull()
        quota.reset()
        assertEquals(StorageQuotaState(), quota.state.value)
        // A refresh that fails keeps what the state had, which is now nothing
        assertNull(quota.refresh())
    }
}

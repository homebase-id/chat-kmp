package id.homebase.core.ui.screens.account

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.security.SecurityProvider
import id.homebase.api.client.storage.StorageQuota
import id.homebase.api.client.storage.StorageUsageProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.core.security.Checked
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class AccountDeletionStatusTest {

    @BeforeTest
    fun main() = Dispatchers.setMain(Dispatchers.Unconfined)

    @AfterTest
    fun reset() = Dispatchers.resetMain()

    @Volatile private var planned: Long? = null
    private val asked = mutableListOf<String>()

    @Test
    fun aDeletionScheduledInTheOwnerConsoleShowsOnReturn() = runBlocking<Unit> {
        val credentials = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("frodo.dotyou.cloud"), "chat", SecureByteArray(ByteArray(16))))
        }
        val http = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath.substringAfterLast('/')
            synchronized(asked) { asked += path }
            respond(if (path == "account-status") """{ "plannedDeletionDate": $planned }""" else "{}")
        })
        val viewModel = AccountSettingsViewModel(StorageQuota(StorageUsageProvider(http, credentials)), SecurityProvider(http, credentials), credentials)
        suspend fun until(date: Long?) = withTimeout(10.seconds) { viewModel.uiState.first { it.plannedDeletion == Checked.Answer(date) } }
        until(null)

        planned = 1764000000000
        viewModel.onAction(AccountSettingsUiAction.CameBack)
        assertEquals(1, synchronized(asked) { asked.count { it == "account-status" } }, "only after going there")
        viewModel.onAction(AccountSettingsUiAction.DeletionPageOpened)
        viewModel.onAction(AccountSettingsUiAction.CameBack)
        until(1764000000000)
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
    }
}

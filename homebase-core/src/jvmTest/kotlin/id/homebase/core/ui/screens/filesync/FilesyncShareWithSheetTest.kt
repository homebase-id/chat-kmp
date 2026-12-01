package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.common.OdinId
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.chat.services.convo.contact.ConnectionCacheRepository
import id.homebase.chat.services.convo.contact.ConnectionService
import id.homebase.core.feed.newInMemoryJdbcDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class FilesyncShareWithSheetTest {
    private val scope = CoroutineScope(SupervisorJob())

    // The sheet reads connected people from it; none are connected, so the groups fill the list.
    @BeforeTest
    fun koin() {
        val credentials = CredentialsManager()
        startKoin {
            modules(module {
                single {
                    ConnectionService(
                        provider = ConnectionNetworkProvider(HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) }), credentials),
                        eventBus = EventBus(),
                        scope = scope,
                        cache = ConnectionCacheRepository(
                            DatabaseManager({ newInMemoryJdbcDriver() }),
                            credentials,
                        ),
                    )
                }
            })
        }
    }

    @AfterTest
    fun stop() {
        stopKoin()
        scope.cancel()
    }

    @Test
    fun aLongListLeavesTheShareButtonWhole() = runComposeUiTest {
        val sharing = FilesyncSharingState(
            on = true,
            offered = FilesyncAccess.entries,
            recipients = (1..20).map { FilesyncAudience.Group(Uuid.random(), "Group $it", listOf(OdinId("member$it.example.com"))) },
        )
        setContent { MaterialTheme { FilesyncShareWithSheet(sharing) {} } }

        val button = onNodeWithTag(FILESYNC_SHARE_SEND_TAG).fetchSemanticsNode()
        val minimum = with(density) { 40.dp.toPx() }
        assertTrue(button.size.height >= minimum, "the Share button is ${button.size.height}px tall, under ${minimum}px")
    }
}

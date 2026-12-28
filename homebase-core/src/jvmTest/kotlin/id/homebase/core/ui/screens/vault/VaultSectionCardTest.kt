package id.homebase.core.ui.screens.vault

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.ui.screens.vault.model.VaultSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class VaultSectionCardTest {
    private val store = LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob()))
    private val koin = koinApplication { modules(module { single { ImageLoader.Builder(PlatformContext.INSTANCE).build() } }) }

    @Test
    fun a_new_entry_shows_when_the_row_is_at_its_start() = runDesktopComposeUiTest(width = 400, height = 400) {
        val entries = (1..20).map { vaultEntry(label = "Entry $it") }
        val section = VaultSection(sectionId = Uuid.random(), fileId = Uuid.random(), title = "Papers", sortOrder = 0, entries = entries)
        var shown by mutableStateOf(section)
        setContent {
            KoinIsolatedContext(koin) {
                MaterialTheme {
                    VaultSectionCard(
                        section = shown,
                        localAttachmentStore = store,
                        onEntryClick = {},
                        onAddEntry = {},
                        onMoveUp = {},
                        onMoveDown = {},
                        onRenameSection = {},
                        onDeleteSection = {},
                        onFilesDropped = {},
                    )
                }
            }
        }
        runOnIdle { shown = section.copy(entries = listOf(vaultEntry(label = "Just added")) + entries) }
        waitForIdle()
        onNodeWithText("Just added").assertIsDisplayed()
    }
}

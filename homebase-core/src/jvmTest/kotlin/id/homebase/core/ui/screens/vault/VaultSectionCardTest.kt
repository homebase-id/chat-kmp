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
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.ui.screens.vault.model.VaultEntry
import id.homebase.core.ui.screens.vault.model.VaultSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class VaultSectionCardTest {
    private val scope = CoroutineScope(SupervisorJob())
    private val koin = koinApplication { modules(module { single { ImageLoader.Builder(PlatformContext.INSTANCE).build() } }) }

    @AfterTest
    fun tearDown() {
        koin.close()
        scope.cancel()
    }

    private fun entry(label: String) = VaultEntry(
        fileId = Uuid.random(),
        uniqueId = Uuid.random(),
        driveId = Uuid.random(),
        fileName = "file.zip",
        label = label,
        contentType = "application/zip",
        sizeBytes = 1024L,
        createdAt = 1_700_000_000_000L,
        previewThumbnail = null,
        keyHeader = KeyHeader.empty(),
        isEncrypted = true,
        versionTag = Uuid.random(),
        groupId = null,
    )

    @Test
    fun a_new_entry_shows_when_the_row_is_at_its_start() = runDesktopComposeUiTest(width = 400, height = 400) {
        val entries = (1..20).map { entry("Entry $it") }
        val section = VaultSection(sectionId = Uuid.random(), fileId = Uuid.random(), title = "Papers", sortOrder = 0, entries = entries)
        val store = LocalAttachmentContextStore(EventBus(), scope)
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
        runOnIdle { shown = section.copy(entries = listOf(entry("Just added")) + entries) }
        waitForIdle()
        onNodeWithText("Just added").assertIsDisplayed()
    }
}

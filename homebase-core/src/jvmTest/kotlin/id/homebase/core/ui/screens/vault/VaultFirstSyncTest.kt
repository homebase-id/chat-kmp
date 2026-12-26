package id.homebase.core.ui.screens.vault

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.FailureKind
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.FirstSync
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.ui.screens.vault.model.VaultSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class VaultFirstSyncTest {
    private val store = LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob()))
    private val section = VaultSection(Uuid.random(), Uuid.random(), "Passports", 0)

    @Test
    fun anEmptyVaultLoadsFailsOrIsEmptyAsItsFirstSyncSays() = runComposeUiTest {
        var firstSync by mutableStateOf<FirstSync>(FirstSync.Running)
        var sections by mutableStateOf(emptyList<VaultSection>())
        var retries = 0
        setContent {
            MaterialTheme {
                VaultContent(
                    sections = sections, unsortedEntries = emptyList(), isLoading = false, isSyncing = false, localAttachmentStore = store,
                    onEntryClick = {}, onAddEntry = {}, onFilesDropped = { _, _ -> }, onMoveUp = {}, onMoveDown = {}, onRenameSection = {},
                    onDeleteSection = {}, onAddSection = {}, firstSync = firstSync, onSyncAgain = { retries++ },
                )
            }
        }
        val empty = "Press + to add a section"
        onAllNodesWithText(empty).assertCountEquals(0)

        firstSync = FirstSync.Failed(FailureKind.Other)
        onNodeWithText("Couldn't load Vault.").assertExists()
        onNodeWithText("Try again").performClick()
        runOnIdle { assertEquals(1, retries) }
        onAllNodesWithText(empty).assertCountEquals(0)

        sections = listOf(section)
        onNodeWithText("Passports").assertExists()

        sections = emptyList()
        firstSync = FirstSync.Ended
        onNodeWithText(empty).assertExists()
    }

    @Test
    fun aShareWaitsForTheSectionsItIsPutIn() {
        assertFalse(VaultUiState(isLoading = false, firstSync = FirstSync.Running).sectionsKnown)
        assertTrue(VaultUiState(isLoading = false, sections = listOf(section), firstSync = FirstSync.Running).sectionsKnown)
        assertTrue(VaultUiState(isLoading = false).sectionsKnown)
    }
}

package id.homebase.core.ui.screens.vault

import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
import id.homebase.core.ui.screens.vault.model.VaultSection
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class VaultFirstSyncTest {
    private val section = VaultSection(Uuid.random(), Uuid.random(), "Passports", 0)

    @Test
    fun aVaultWithASectionHasSomethingToShow() {
        assertTrue(VaultUiState(isLoading = false).hasNothing)
        assertFalse(VaultUiState(isLoading = false, sections = listOf(section)).hasNothing)
    }

    @Test
    fun aShareWaitsForTheSectionsItIsPutIn() {
        assertFalse(VaultUiState(isLoading = false, firstSync = FirstSync.Running).sectionsKnown)
        assertFalse(VaultUiState(isLoading = false, sections = listOf(section), firstSync = FirstSync.Running).sectionsKnown)
        assertFalse(VaultUiState(isLoading = false, firstSync = FirstSync.Failed(FailureKind.Network)).sectionsKnown)
        assertTrue(VaultUiState(isLoading = false, sections = listOf(section), firstSync = FirstSync.Failed(FailureKind.Network)).sectionsKnown)
        assertTrue(VaultUiState(isLoading = false).sectionsKnown)
    }
}

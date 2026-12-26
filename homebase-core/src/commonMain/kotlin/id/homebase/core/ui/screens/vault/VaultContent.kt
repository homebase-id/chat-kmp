@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.vault

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.api.sync.FirstSync
import id.homebase.chat.miniapp.FirstSyncScreen
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.ui.screens.vault.components.VaultEmptyState
import id.homebase.core.ui.screens.vault.model.VaultEntry
import id.homebase.core.ui.screens.vault.model.VaultSection
import id.homebase.resources.MR
import id.homebase.resources.vault_label
import id.homebase.resources.vault_unsorted
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.ExperimentalUuidApi
import io.github.vinceglb.filekit.PlatformFile
import kotlin.uuid.Uuid

@Composable
fun VaultContent(
    sections: List<VaultSection>,
    unsortedEntries: List<VaultEntry>,
    isLoading: Boolean,
    isSyncing: Boolean,
    localAttachmentStore: LocalAttachmentContextStore,
    onEntryClick: (VaultEntry) -> Unit,
    onAddEntry: (VaultSection) -> Unit,
    onFilesDropped: (VaultSection, List<PlatformFile>) -> Unit,
    onMoveUp: (VaultSection) -> Unit,
    onMoveDown: (VaultSection) -> Unit,
    onRenameSection: (VaultSection) -> Unit,
    onDeleteSection: (VaultSection) -> Unit,
    onAddSection: () -> Unit,
    modifier: Modifier = Modifier,
    lazyListState: LazyListState = rememberLazyListState(),
    // Per-section horizontal scroll states, keyed by sectionId and owned by the
    // caller (VaultScreen) so they outlive this composable being torn down when
    // the full-screen overlay opens/closes. Default is a throwaway map for
    // previews/tests, where surviving the overlay swap is irrelevant.
    sectionRowStates: MutableMap<Uuid, LazyListState> = mutableMapOf(),
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    firstSync: FirstSync = FirstSync.Ended,
    onSyncAgain: () -> Unit = {},
) {
    when {
        firstSync.unfinished && sections.isEmpty() && unsortedEntries.isEmpty() -> Box(modifier) {
            FirstSyncScreen(firstSync, MR.string.vault_label, onSyncAgain)
        }

        (isLoading || isSyncing) && sections.isEmpty() && unsortedEntries.isEmpty() -> {
            Box(
                modifier = modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        }

        sections.isEmpty() && unsortedEntries.isEmpty() -> {
            VaultEmptyState(
                onAddSection = onAddSection,
                modifier = modifier,
            )
        }

        else -> {
            LazyColumn(
                state = lazyListState,
                modifier = modifier,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (unsortedEntries.isNotEmpty()) {
                    item(key = UNSORTED_KEY) {
                        VaultSectionCard(
                            modifier = Modifier.animateItem(),
                            section = VaultSection(sectionId = Uuid.NIL, fileId = Uuid.NIL, title = stringResource(MR.string.vault_unsorted), sortOrder = -1, entries = unsortedEntries),
                            localAttachmentStore = localAttachmentStore,
                            rowState = sectionRowStates.getOrPut(Uuid.NIL) { LazyListState() },
                            onEntryClick = onEntryClick,
                            onAddEntry = {},
                            onFilesDropped = {},
                            onMoveUp = {},
                            onMoveDown = {},
                            onRenameSection = {},
                            onDeleteSection = {},
                            editable = false,
                            sharedTransitionScope = sharedTransitionScope,
                            animatedVisibilityScope = animatedVisibilityScope,
                        )
                    }
                }
                items(sections, key = { it.sectionId }) { section ->
                    // getOrPut on the hoisted map gives each section a stable row
                    // state that persists across the overlay open/close. Created
                    // lazily the first time a section is composed.
                    val rowState = sectionRowStates.getOrPut(section.sectionId) { LazyListState() }
                    VaultSectionCard(
                        modifier = Modifier.animateItem(),
                        section = section,
                        localAttachmentStore = localAttachmentStore,
                        rowState = rowState,
                        onEntryClick = { onEntryClick(it) },
                        onAddEntry = { onAddEntry(section) },
                        onFilesDropped = { onFilesDropped(section, it) },
                        onMoveUp = { onMoveUp(section) },
                        onMoveDown = { onMoveDown(section) },
                        onRenameSection = { onRenameSection(section) },
                        onDeleteSection = { onDeleteSection(section) },
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                    )
                }
            }
        }
    }
}

private const val UNSORTED_KEY = "unsorted"

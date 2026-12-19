package id.homebase.core.ui.screens.vault

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.screens.vault.model.VaultSection
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.SegmentGap
import id.homebase.core.widget.segmentedShape
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.vault_share_no_section
import id.homebase.resources.vault_share_pick_section
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
@Composable
internal fun VaultShareSectionDialog(
    sections: List<VaultSection>,
    onPick: (Uuid) -> Unit,
    onDismiss: () -> Unit,
) {
    AdaptiveSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = if (isDialog) 0.dp else 8.dp, bottom = if (isDialog) 8.dp else 24.dp),
        ) {
            Text(
                text = stringResource(MR.string.vault_share_pick_section),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            if (sections.isEmpty()) {
                Text(
                    text = stringResource(MR.string.vault_share_no_section),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            ) {
                sections.forEachIndexed { index, section ->
                    // The new ListItem changes the layout: needs checking on phone and desktop.
                    @Suppress("DEPRECATION")
                    ListItem(
                        headlineContent = { Text(section.title) },
                        colors = ListItemDefaults.colors(containerColor = HomebaseTheme.extendedColors.neutralSurface),
                        modifier = Modifier
                            .clip(segmentedShape(index, sections.size))
                            .clickable { dismiss { onPick(section.sectionId) } },
                    )
                }
            }
            if (isDialog) {
                TextButton(onClick = { dismiss() }, modifier = Modifier.align(Alignment.End).padding(top = 8.dp)) {
                    Text(stringResource(MR.string.cancel))
                }
            }
        }
    }
}

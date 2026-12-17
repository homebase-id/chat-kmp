package id.homebase.core.ui.screens.location

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.location_locatable_broken_cd
import id.homebase.resources.location_locatable_card_broken
import id.homebase.resources.location_locatable_card_stale
import id.homebase.resources.location_locatable_card_stale_cd
import id.homebase.resources.location_locatable_section
import id.homebase.resources.location_locatable_unreachable_cd
import org.jetbrains.compose.resources.stringResource

/** The people I can locate at a glance, each flagged when something is wrong. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocatableFacesCard(faces: List<LocatableFace>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(onClick = onClick, modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(MR.string.location_locatable_section),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                faces.forEach { LocatableFaceItem(it) }
            }
            faces.namesFlagged(LocateFlag.Broken)?.let {
                Text(stringResource(MR.string.location_locatable_card_broken, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            faces.namesFlagged(LocateFlag.Stale)?.let {
                Text(stringResource(MR.string.location_locatable_card_stale, it), style = MaterialTheme.typography.bodyMedium, color = HomebaseTheme.extendedColors.warning)
            }
        }
    }
}

private fun List<LocatableFace>.namesFlagged(flag: LocateFlag): String? =
    filter { it.flag == flag }.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.contact.name }

@Composable
private fun LocatableFaceItem(face: LocatableFace) {
    Column(modifier = Modifier.width(56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BadgedBox(
            badge = {
                face.flag?.let { flag ->
                    val description = stringResource(
                        when (flag) {
                            LocateFlag.Broken -> MR.string.location_locatable_broken_cd
                            LocateFlag.Stale -> MR.string.location_locatable_card_stale_cd
                            LocateFlag.Unreachable -> MR.string.location_locatable_unreachable_cd
                        }
                    )
                    Badge(
                        containerColor = when (flag) {
                            LocateFlag.Broken -> MaterialTheme.colorScheme.error
                            LocateFlag.Stale -> HomebaseTheme.extendedColors.warning
                            LocateFlag.Unreachable -> MaterialTheme.colorScheme.outline
                        },
                        modifier = Modifier.semantics { contentDescription = description },
                    )
                }
            },
        ) {
            IdentityAvatar(odinId = face.contact.odinId, displayName = face.contact.name, options = AvatarOptions(size = 44.dp))
        }
        Text(
            text = face.contact.name,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

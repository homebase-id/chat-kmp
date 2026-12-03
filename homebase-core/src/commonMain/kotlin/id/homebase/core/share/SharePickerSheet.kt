package id.homebase.core.share

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.screens.card.groupedShape
import id.homebase.core.ui.screens.profile.PanelHeader
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.share_picker_title
import org.jetbrains.compose.resources.stringResource

private val pickerDestinations = listOf(ShareDestination.Moments, ShareDestination.WebDrop)

@Composable
fun SharePickerSheet(onPick: (ShareDestination) -> Unit, onDismiss: () -> Unit) {
    AdaptiveSheet(onDismiss = onDismiss) {
        SharePickerContent(onPick = { destination -> dismiss { onPick(destination) } })
    }
}

@Composable
internal fun SharePickerContent(onPick: (ShareDestination) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        PanelHeader(Icons.Outlined.Share, stringResource(MR.string.share_picker_title), modifier = Modifier.padding(bottom = 16.dp))
        pickerDestinations.forEachIndexed { index, destination ->
            ShareDestinationRow(
                destination = destination,
                onClick = { onPick(destination) },
                shape = groupedShape(index, pickerDestinations.size),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }
    }
}

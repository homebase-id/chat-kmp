package id.homebase.core.share

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.screens.profile.PanelHeader
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.share_picker_files
import id.homebase.resources.share_picker_title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

private val pickerDestinations = listOf(ShareDestination.Moments, ShareDestination.WebDrop)

@Composable
fun SharePickerSheet(onPick: (ShareDestination) -> Unit, onDismiss: () -> Unit) {
    val processor = koinInject<ShareContentProcessor>()
    val fileCount by produceState(0, processor) {
        value = withContext(Dispatchers.Default) { processor.readPendingContent()?.fileNames?.size ?: 0 }
    }
    AdaptiveSheet(onDismiss = onDismiss) {
        SharePickerContent(
            destinations = pickerDestinations,
            fileCount = fileCount,
            onDialog = isDialog,
            onPick = { destination -> dismiss { onPick(destination) } },
        )
    }
}

@Composable
internal fun SharePickerContent(destinations: List<ShareDestination>, fileCount: Int, onDialog: Boolean, onPick: (ShareDestination) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
        PanelHeader(
            icon = Icons.Outlined.Share,
            title = stringResource(MR.string.share_picker_title),
            subtitle = if (fileCount > 0) pluralStringResource(MR.plurals.share_picker_files, fileCount, fileCount) else null,
            modifier = Modifier.padding(bottom = 20.dp),
        )
        ShareDestinationGroup(
            destinations = destinations,
            onPick = onPick,
            // The wide dialog's elevated surface is as light as the highest container; the lowest one stands out from it instead.
            containerColor = if (onDialog) colors.surfaceContainerLowest else colors.surfaceContainerHighest,
        )
    }
}

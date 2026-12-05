package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import id.homebase.api.image.MediaQuality
import id.homebase.api.video.isHlsVideo
import id.homebase.common.util.formatBytes
import id.homebase.core.settings.label
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.SettingsOptionRow
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.resources.MR
import id.homebase.resources.photobase_share_location
import id.homebase.resources.photobase_share_location_off
import id.homebase.resources.photobase_share_location_on
import id.homebase.resources.photobase_share_original_video_keeps
import id.homebase.resources.photobase_share_size_about
import id.homebase.resources.photobase_share_title
import id.homebase.resources.share
import org.jetbrains.compose.resources.stringResource

/** Asks how [item] goes to another app: its size and whether its location goes with it. */
@Composable
internal fun PhotoShareSheet(item: PhotoGalleryItem, onShare: (ShareChoice) -> Unit, onDismiss: () -> Unit) {
    val sizes = remember(item) { item.shareSizes() }
    // An HLS video's location lives in its header content, not the file, so its Original has none to keep.
    val untouchedVideo = remember(item) { item.payload.isVideo() && !item.payload.isHlsVideo }
    var choice by remember(item) { mutableStateOf(DefaultShareChoice) }
    // Only a transcode strips a video, so its untouched original goes with whatever it carries.
    val keepsLocation = untouchedVideo && choice.quality == MediaQuality.ORIGINAL
    // Fully open, or its Share button starts below the screen's edge.
    AdaptiveSheet(onDismiss = onDismiss, expandFully = true) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(
                stringResource(MR.string.photobase_share_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Column(Modifier.selectableGroup()) {
                MediaQuality.entries.forEach { quality ->
                    val size = sizes[quality]?.let(::formatBytes)
                    SettingsOptionRow(
                        label = stringResource(quality.label),
                        selected = choice.quality == quality,
                        onClick = { choice = choice.copy(quality = quality) },
                        supportingText = size?.let { if (quality == MediaQuality.ORIGINAL) it else stringResource(MR.string.photobase_share_size_about, it) },
                        modifier = Modifier.testTag("photoShareQuality_${quality.code}"),
                    )
                }
            }
            SettingsRow(
                icon = Icons.Outlined.LocationOn,
                title = stringResource(MR.string.photobase_share_location),
                action = SettingsRowAction.Toggle(
                    checked = choice.location || keepsLocation,
                    enabled = !keepsLocation,
                    onCheckedChange = { choice = choice.copy(location = it) },
                ),
                supportingText = stringResource(
                    when {
                        keepsLocation -> MR.string.photobase_share_original_video_keeps
                        choice.location -> MR.string.photobase_share_location_on
                        else -> MR.string.photobase_share_location_off
                    },
                ),
                modifier = Modifier.testTag("photoShareLocation"),
            )
            Button(
                onClick = { onShare(choice) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("photoShareConfirm"),
            ) { Text(stringResource(MR.string.share)) }
        }
    }
}

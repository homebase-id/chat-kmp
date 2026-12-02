package id.homebase.common.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.drop_files_count
import id.homebase.resources.drop_folders_subtitle
import id.homebase.resources.drop_images_count
import io.github.vinceglb.filekit.PlatformFile
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Immutable
sealed interface FileDropPreview {
    /** Over the target, but its files can't be counted until the drop: X11 surrenders them only then, and a folder isn't walked before. */
    data object Unreadable : FileDropPreview

    data class Attachable(val total: Int, val images: Int) : FileDropPreview

    /** Readable, and nothing in it can be sent — folders, or entries we can't open. */
    data object Rejected : FileDropPreview
}

/**
 * Makes the node accept files dragged in from outside the app while [enabled]. [onDragPreviewChanged] gets a preview
 * while a drag hovers and null when it leaves or ends, or when the target is disabled or disposed mid-hover;
 * [onFilesDropped] gets the dropped files once, folders excluded unless [acceptFolders], when a dropped folder comes
 * as it is, for the caller to walk, and its hover shows the wording's hint rather than a count.
 * Desktop and web only; Android and iOS have no external file-drag source and return the modifier unchanged.
 * A browser hands over no folder as a file, so web leaves folders out whatever [acceptFolders] says.
 */
@Composable
expect fun Modifier.fileDropTarget(
    enabled: Boolean,
    onDragPreviewChanged: (FileDropPreview?) -> Unit,
    onFilesDropped: (List<PlatformFile>) -> Unit,
    acceptFolders: Boolean = false,
): Modifier

internal data class DropItem(val kind: String, val mimeType: String, val isDirectory: Boolean)

internal fun dropPreviewOf(items: List<DropItem>): FileDropPreview {
    val attachable = items.filter { it.kind == "file" && !it.isDirectory }
    if (attachable.isEmpty()) return FileDropPreview.Rejected
    return FileDropPreview.Attachable(
        total = attachable.size,
        images = attachable.count { it.mimeType.startsWith("image/") },
    )
}

/** What an app's drop overlay says: [hint] stands in for the file count while the drag can't be read yet. */
@Immutable
data class FileDropWording(
    val title: StringResource,
    val hint: StringResource,
    val rejectedTitle: StringResource,
    val rejectedHint: StringResource = MR.string.drop_folders_subtitle,
)

@Composable
fun FileDropZone(
    enabled: Boolean,
    wording: FileDropWording,
    onFilesDropped: (List<PlatformFile>) -> Unit,
    modifier: Modifier = Modifier,
    acceptFolders: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    var preview by remember { mutableStateOf<FileDropPreview?>(null) }
    Box(modifier.fileDropTarget(enabled, onDragPreviewChanged = { preview = it }, onFilesDropped = onFilesDropped, acceptFolders = acceptFolders)) {
        content()
        FileDropOverlay(preview, wording, Modifier.matchParentSize())
    }
}

/** The hover feedback on its own, for a target whose overlay can't sit in the same box; otherwise use [FileDropZone]. */
@Composable
fun FileDropOverlay(preview: FileDropPreview?, wording: FileDropWording, modifier: Modifier = Modifier) {
    // Retained so the card keeps its copy through the exit fade, after the drag reports null.
    var shown by remember { mutableStateOf<FileDropPreview>(FileDropPreview.Unreadable) }
    if (preview != null && preview != shown) shown = preview

    AnimatedVisibility(
        visible = preview != null,
        enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
        exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
        modifier = modifier,
    ) {
        val rejected = shown is FileDropPreview.Rejected
        val accent = if (rejected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        val heading = stringResource(if (rejected) wording.rejectedTitle else wording.title)
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)),
        ) {
            val compact = maxHeight < CARD_NEEDS_HEIGHT * LocalDensity.current.fontScale || maxWidth < CARD_NEEDS_WIDTH
            val boundaryShape = if (compact) MaterialTheme.shapes.large else MaterialTheme.shapes.extraLarge
            Box(
                modifier = Modifier.fillMaxSize()
                    // In compact, 1dp keeps the stroke's outer half inside a parent that clips.
                    .padding(if (compact) 1.dp else 24.dp)
                    .background(accent.copy(alpha = 0.07f), boundaryShape)
                    .dashedBorder(accent, boundaryShape, width = 2.dp, dash = 14.dp, gap = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (compact) {
                    Text(
                        text = heading,
                        style = MaterialTheme.typography.titleMedium,
                        color = accent,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                } else {
                    val scale = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
                    FileDropCard(
                        preview = shown,
                        heading = heading,
                        wording = wording,
                        accent = accent,
                        modifier = Modifier.padding(24.dp)
                            .animateEnterExit(enter = scaleIn(scale, initialScale = 0.92f), exit = scaleOut(scale, targetScale = 0.92f)),
                    )
                }
            }
        }
    }
}

// The card plus both insets with a one-line heading; anything smaller gets the heading alone.
private val CARD_NEEDS_HEIGHT = 320.dp
private val CARD_NEEDS_WIDTH = 440.dp

@Composable
private fun FileDropCard(preview: FileDropPreview, heading: String, wording: FileDropWording, accent: Color, modifier: Modifier = Modifier) {
    val onAccent = if (preview is FileDropPreview.Rejected) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.widthIn(min = 280.dp, max = 400.dp)
                .padding(horizontal = 32.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier.size(64.dp).background(accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = preview.icon(),
                    contentDescription = null,
                    tint = onAccent,
                    modifier = Modifier.size(30.dp),
                )
            }
            Text(
                text = heading,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
            Text(
                text = preview.supportingText(wording),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun FileDropPreview.icon(): ImageVector = when {
    this is FileDropPreview.Rejected -> Icons.Outlined.FolderOff
    this is FileDropPreview.Attachable && images == total -> Icons.Outlined.Image
    else -> Icons.Outlined.UploadFile
}

@Composable
private fun FileDropPreview.supportingText(wording: FileDropWording): String = when {
    this is FileDropPreview.Rejected -> stringResource(wording.rejectedHint)
    this is FileDropPreview.Attachable && images == total ->
        pluralStringResource(MR.plurals.drop_images_count, total, total)
    this is FileDropPreview.Attachable ->
        pluralStringResource(MR.plurals.drop_files_count, total, total)
    else -> stringResource(wording.hint)
}

package id.homebase.chat.widget

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.conversationlist.UploadStatus
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.theme.Dimens
import id.homebase.core.util.fileKindOf
import id.homebase.core.util.formatFileSize
import id.homebase.resources.MR
import id.homebase.resources.chat_message_download_file
import id.homebase.resources.chat_message_file_type_icon
import id.homebase.resources.chat_message_pdf_preview
import id.homebase.resources.cd_upload_complete
import id.homebase.resources.upload_done
import id.homebase.resources.upload_finalizing
import id.homebase.resources.upload_preparing
import id.homebase.resources.upload_sending
import id.homebase.resources.upload_step_percent
import id.homebase.resources.upload_uploading
import org.jetbrains.compose.resources.stringResource

@Composable
fun DocumentMediaItem(
    payload: PayloadDescriptor,
    modifier: Modifier = Modifier,
    onDownloadClick: () -> Unit,
    onLongPress: () -> Unit,
    onClick: () -> Unit = onDownloadClick,
    isDownloading: Boolean = false,
    previewImageData: HomebaseImageData? = null,
    showDownloadButton: Boolean = true,
    uploadStatus: UploadStatus? = null,
) {
    // An older markdown document's name is its whole descriptor content, which appContent() returns.
    val fileName = payload.filename() ?: payload.appContent()?.takeIf { it.isNotBlank() } ?: payload.key
    val fileSize = payload.bytesWritten?.formatFileSize() ?: ""
    val fileIcon = fileKindOf(payload.contentType, fileName).icon
    val upload = uploadStatus?.takeIf { it.showsMediaOverlay(LocalUploadConnected.current) }
    val subtitle = upload?.inlineLabel() ?: fileSize

    Column(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(Dimens.Message.cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            )
    ) {
        if (previewImageData != null) {
            HomebaseImage(
                imageData = previewImageData,
                modifier = Modifier.fillMaxWidth().height(180.dp),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                contentDescription = stringResource(MR.string.chat_message_pdf_preview),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // File Icon
            Box(
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                if (upload != null) {
                    UploadIndicator(upload)
                } else {
                    Icon(
                        imageVector = fileIcon,
                        contentDescription = stringResource(MR.string.chat_message_file_type_icon),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // File Details
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (showDownloadButton && upload == null) {
                Spacer(modifier = Modifier.width(8.dp))

                IconButton(onClick = { onDownloadClick() }, modifier = Modifier.size(40.dp).testTag("downloadButton")) {
                    if (isDownloading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            modifier = Modifier.testTag("downloadButtonIcon"),
                            imageVector = Icons.Default.Download,
                            contentDescription = stringResource(MR.string.chat_message_download_file),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UploadStatus.inlineLabel(): String = when (this) {
    UploadStatus.Preparing -> stringResource(MR.string.upload_preparing)
    UploadStatus.Sending -> stringResource(MR.string.upload_sending)
    is UploadStatus.Processing ->
        if (progress > 0f) stringResource(MR.string.upload_step_percent, phase.uploadLabel(), (progress * 100).toInt())
        else phase.uploadLabel()
    is UploadStatus.Uploading ->
        if (progress >= 1f) stringResource(MR.string.upload_finalizing)
        else stringResource(MR.string.upload_step_percent, stringResource(MR.string.upload_uploading), (progress * 100).toInt())
    UploadStatus.Completed -> stringResource(MR.string.upload_done)
}

@Composable
private fun UploadIndicator(status: UploadStatus) {
    val fraction = when (status) {
        is UploadStatus.Processing -> status.progress.takeIf { it > 0f }
        is UploadStatus.Uploading -> status.progress.takeIf { it < 1f }
        else -> null
    }
    when {
        status == UploadStatus.Completed -> Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = stringResource(MR.string.cd_upload_complete),
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        fraction != null -> {
            val progress by animateFloatAsState(fraction, MaterialTheme.motionScheme.defaultEffectsSpec())
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.size(24.dp),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f),
                strokeWidth = 2.dp,
            )
        }
        else -> CircularProgressIndicator(
            modifier = Modifier.size(24.dp),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            strokeWidth = 2.dp,
        )
    }
}

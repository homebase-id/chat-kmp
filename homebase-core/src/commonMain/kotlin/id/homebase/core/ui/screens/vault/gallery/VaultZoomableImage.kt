package id.homebase.core.ui.screens.vault.gallery

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.services.LocalAttachmentContext
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.collectContext
import id.homebase.core.media.MediaPendingOverlay
import id.homebase.core.media.MediaUnavailablePlaceholder
import id.homebase.core.media.subsample.FlightEnd
import id.homebase.core.media.subsample.SubSamplingImageSource
import id.homebase.core.media.subsample.ZoomableSubSamplingImage
import id.homebase.core.ui.screens.vault.model.VaultEntry
import id.homebase.core.ui.screens.vault.model.imageDataFor
import id.homebase.resources.MR
import id.homebase.resources.vault_error_image_unavailable
import org.jetbrains.compose.resources.stringResource
import id.homebase.core.image.mediaSharedKey


@Composable
fun VaultZoomableImage(
    file: VaultEntry,
    descriptor: PayloadDescriptor,
    localAttachmentStore: LocalAttachmentContextStore,
    onToggleUI: () -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    showsHdr: Boolean = false,
) {
    val localImage by localAttachmentStore.collectContext(file.uniqueId, descriptor.key)
    val localFilePath = (localImage as? LocalAttachmentContext.Image)?.localFilePath

    val previewThumbnail = remember(descriptor.previewThumbnail, file.previewThumbnail) {
        descriptor.previewThumbnail?.toEmbeddedThumb() ?: file.previewThumbnail
    }

    // The photo's true aspect ratio for the destination's aspect-box hero, so
    // the square grid tile uncrops into the whole photo with no snap on open or
    // close. Prefer the locally-captured aspect; else the server thumbnail's
    // pixel dimensions (the same source chat uses in MediaItem.kt).
    val heroAspect = remember(localImage, descriptor) {
        (localImage as? LocalAttachmentContext.Image)?.aspectRatio?.takeIf { it.isFinite() && it > 0f }
            ?: run {
                val thumb = descriptor.thumbnails?.lastOrNull() ?: descriptor.previewThumbnail
                val w = thumb?.pixelWidth
                val h = thumb?.pixelHeight
                if (w != null && h != null && w > 0 && h > 0) w.toFloat() / h.toFloat() else null
            }
    }

    val isPending = descriptor.iv == null

    if (localFilePath != null) {
        val source = remember(localFilePath) {
            SubSamplingImageSource.LocalFile(filePath = localFilePath)
        }
        Box(modifier = Modifier.fillMaxSize()) {
            ZoomableSubSamplingImage(
                source = source,
                modifier = Modifier.fillMaxSize(),
                contentDescription = file.label?.ifBlank { null } ?: file.fileName,
                onTap = onToggleUI,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
                sharedContentStateKey = mediaSharedKey(file.fileId, descriptor.key),
                heroContentAspect = heroAspect,
                // The card can't tell the photo's shape as this viewer does, so the two still fade.
                flightEnd = FlightEnd.CrossFade,
                showsHdr = showsHdr,
            )
            if (isPending) {
                MediaPendingOverlay(onTap = onToggleUI)
            }
        }
    } else if (isPending) {
        MediaPendingOverlay(onTap = onToggleUI)
    } else {
        val remoteSource =
            remember(file.fileId, descriptor.key, descriptor.iv, descriptor.lastModified, previewThumbnail) {
                val imageData = file.imageDataFor(
                    descriptor,
                    loadFullPayload = true,
                    previewThumbnail = previewThumbnail,
                ) ?: return@remember null
                SubSamplingImageSource.Remote(imageData)
            }
        if (remoteSource != null) {
            ZoomableSubSamplingImage(
                source = remoteSource,
                modifier = Modifier.fillMaxSize(),
                contentDescription = file.label?.ifBlank { null } ?: file.fileName,
                onTap = onToggleUI,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
                sharedContentStateKey = mediaSharedKey(file.fileId, descriptor.key),
                heroContentAspect = heroAspect,
                // The card can't tell the photo's shape as this viewer does, so the two still fade.
                flightEnd = FlightEnd.CrossFade,
                showsHdr = showsHdr,
            )
        } else {
            MediaUnavailablePlaceholder(
                message = stringResource(MR.string.vault_error_image_unavailable),
                icon = Icons.Outlined.Image,
                onTap = onToggleUI,
            )
        }
    }
}


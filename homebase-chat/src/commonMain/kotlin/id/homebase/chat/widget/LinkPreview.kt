package id.homebase.chat.widget

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.client.link.LinkPreview
import id.homebase.api.client.link.imageBytes
import id.homebase.api.client.payload.PeerFileRef
import id.homebase.api.file.CONTENT_TYPE_JSON
import id.homebase.chat.services.builder.LinkPreviewDescriptor
import id.homebase.chat.services.builder.linkPreviewInJsonPayload
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.image.ImageSize
import id.homebase.core.ui.theme.Dimens
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.cd_link_preview_image
import id.homebase.resources.cd_link_preview_loading
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

private val ImageMaxHeight = 180.dp
private const val OpenGraphAspectRatio = 1.91f
private const val MaxImageAspectRatio = 4f
private val ImageCornerShape = RoundedCornerShape(
    topStart = Dimens.Message.cornerRadius, topEnd = Dimens.Message.cornerRadius
)

// Not descriptor.imageWidth/Height: those echo the page's og:image tags (linktr.ee: 600x600 for a 1200x630 file).
private fun EmbeddedThumb?.aspectRatio(): Float =
    this?.takeIf { it.pixelWidth > 0 && it.pixelHeight > 0 }
        ?.let { it.pixelWidth.toFloat() / it.pixelHeight }
        ?: OpenGraphAspectRatio

// Width always spans the card so Crop can never leave bars; only the height follows the image.
private fun Modifier.linkPreviewImageSize(
    aspectRatio: Float,
    maxHeight: Dp = ImageMaxHeight,
): Modifier = layout { measurable, constraints ->
    val ratio = aspectRatio.coerceAtMost(MaxImageAspectRatio)
    val capPx = maxHeight.roundToPx()
    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else (capPx * ratio).roundToInt()
    val height = constraints.constrainHeight((width / ratio).roundToInt().coerceAtMost(capPx))
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { placeable.place(0, 0) }
}

// ─── Shared text content ────────────────────────────────────────────────────

@Composable
private fun LinkPreviewTextContent(
    title: String,
    description: String,
    domain: String,
    maxTitleLines: Int = 2,
    maxDescriptionLines: Int = 3,
) {
    if (title.isNotEmpty()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            maxLines = maxTitleLines,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface
        )
    }

    if (description.isNotEmpty()) {
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = maxDescriptionLines,
            overflow = TextOverflow.Ellipsis
        )
    }

    Spacer(modifier = Modifier.height(if (maxTitleLines > 1) 8.dp else 4.dp))

    Text(
        text = domain,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun Modifier.compactLinkPreviewContainer(): Modifier = fillMaxWidth()
    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(12.dp))
    .clip(RoundedCornerShape(12.dp))

@Composable
private fun CompactLinkPreviewCancelButton(onCancel: () -> Unit) {
    IconButton(onClick = onCancel, modifier = Modifier.padding(8.dp)) {
        Icon(imageVector = Icons.Default.Close, contentDescription = stringResource(MR.string.cancel))
    }
}

@Composable
fun LinkPreviewLoadingCard(
    url: String,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loadingDescription = stringResource(MR.string.cd_link_preview_loading)
    Row(
        modifier = modifier.compactLinkPreviewContainer(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.padding(start = 12.dp).size(20.dp)
                .semantics { contentDescription = loadingDescription },
            strokeWidth = 2.dp,
        )
        Column(modifier = Modifier.weight(1f).padding(12.dp)) {
            LinkPreviewTextContent(title = "", description = "", domain = extractDomain(url), maxTitleLines = 1)
        }
        CompactLinkPreviewCancelButton(onCancel)
    }
}

// ─── Sender-side card (base64 images from LinkPreview) ──────────────────────

/**
 * A card-style preview for web links — sender side.
 *
 * Displays an image decoded from base64, title, description, and domain. When clicked, opens the
 * URL in the system browser.
 *
 * @param linkPreview The link preview data to display.
 * @param modifier Modifier for the composable.
 * @param isCompact If true, renders side-by-side layout suitable for input bars.
 * @param onCancel Callback when cancel button is clicked (only visible if not null).
 */
@OptIn(ExperimentalEncodingApi::class, ExperimentalResourceApi::class)
@Composable
fun LinkPreviewCard(
    linkPreview: LinkPreview,
    modifier: Modifier = Modifier,
    isCompact: Boolean = false,
    onCancel: (() -> Unit)? = null
) {
    val uriHandler = LocalUriHandler.current

    val imageBitmap = remember(linkPreview.imageUrl) {
        linkPreview.imageUrl?.let {
            try {
                val base64Data = it.substringAfter("base64,")
                Base64.decode(base64Data).decodeToImageBitmap()
            } catch (e: Exception) {
                null
            }
        }
    }

    val domain = extractDomain(linkPreview.url)

    if (isCompact) {
        Row(
            modifier = modifier.compactLinkPreviewContainer().clickable { uriHandler.openUri(linkPreview.url) },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(12.dp)) {
                LinkPreviewTextContent(
                    title = linkPreview.title,
                    description = linkPreview.description,
                    domain = domain,
                    maxTitleLines = 1,
                    maxDescriptionLines = 1,
                )
            }

            if (imageBitmap != null) {
                Box(modifier = Modifier.height(80.dp).aspectRatio(1f)) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = stringResource(MR.string.cd_link_preview_image),
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop
                    )
                    if (onCancel != null) {
                        IconButton(
                            onClick = onCancel,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(24.dp),
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface.copy(
                                    alpha = 0.7f
                                )
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(MR.string.cancel),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            } else if (onCancel != null) {
                CompactLinkPreviewCancelButton(onCancel)
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth().clickable { uriHandler.openUri(linkPreview.url) }) {
            Column {
                Box {
                    if (imageBitmap != null) {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = stringResource(MR.string.cd_link_preview_image),
                            modifier = Modifier.linkPreviewImageSize(
                                imageBitmap.width.toFloat() / imageBitmap.height
                            ).clip(ImageCornerShape),
                            contentScale = ContentScale.Crop
                        )
                    }
                    if (onCancel != null) {
                        IconButton(
                            onClick = onCancel,
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface.copy(
                                    alpha = 0.7f
                                )
                            )
                        ) { Icon(imageVector = Icons.Default.Close, contentDescription = stringResource(MR.string.cancel)) }
                    }
                }

                Column(modifier = Modifier.padding(12.dp)) {
                    LinkPreviewTextContent(
                        title = linkPreview.title,
                        description = linkPreview.description,
                        domain = domain,
                    )
                }
            }
        }
    }
}

// ─── Receiver-side card (image from drive via HomebaseImage) ─────────────────

/**
 * A card-style preview for received link previews — receiver side.
 *
 * Renders the image via [HomebaseImage] using the drive file/payload information, with progressive
 * loading from [previewThumbnail].
 *
 * @param descriptor The link preview descriptor metadata.
 * @param fileId Drive file ID for fetching the image payload.
 * @param driveId Drive ID where the file lives.
 * @param payloadKey Payload key (e.g. `PAYLOAD_KEY_LINKS`).
 * @param keyHeader Key header for decryption.
 * @param previewThumbnail Optional embedded tiny thumbnail for instant display.
 * @param isUploading If true, the message is still being sent and its payload does not yet exist on
 * the drive — render a local image instead of attempting a drive fetch.
 * @param localImagePath Optional path to the plaintext local copy of the OG image (the same temp
 * file that feeds the upload pipeline). When present during [isUploading] it renders crisp and
 * full-resolution, mirroring how a pending sent IMAGE shows its local file. Falls back to the 20px
 * embedded [previewThumbnail] when absent (e.g. a pending message restored after app restart).
 * @param modifier Modifier for the composable.
 */
@OptIn(ExperimentalEncodingApi::class)
@Composable
fun LinkPreviewCard(
    descriptor: LinkPreviewDescriptor,
    fileId: Uuid,
    driveId: Uuid,
    payloadKey: String,
    keyHeader: KeyHeader,
    previewThumbnail: EmbeddedThumb? = null,
    isUploading: Boolean = false,
    localImagePath: String? = null,
    modifier: Modifier = Modifier,
    imageMaxHeight: Dp = ImageMaxHeight,
    onOpen: ((url: String) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    payloadContentType: String? = null,
    peer: PeerFileRef? = null,
) {
    val uriHandler = LocalUriHandler.current
    val imageData = remember(driveId, fileId, payloadKey, peer) {
        HomebaseImageData(
            driveId = driveId,
            fileId = fileId,
            payloadKey = payloadKey,
            previewThumbnail = previewThumbnail,
            isEncrypted = true,
            keyHeader = keyHeader,
            loadFullPayload = true,
            peer = peer,
        )
    }
    val isJsonPayload = payloadContentType?.startsWith(CONTENT_TYPE_JSON) == true
    val jsonPreview = if (isJsonPayload && !isUploading && (descriptor.hasImage || descriptor.title.isEmpty())) {
        jsonLinkPreview(imageData, descriptor.url)
    } else {
        null
    }
    val webPreview = jsonPreview?.preview
    val url = descriptor.url.ifEmpty { webPreview?.url.orEmpty() }
    val title = descriptor.title.ifEmpty { webPreview?.title.orEmpty() }
    val description = descriptor.description.ifEmpty { webPreview?.description.orEmpty() }
    val domain = extractDomain(url)

    val imageModifier = Modifier
        .linkPreviewImageSize(previewThumbnail.aspectRatio(), imageMaxHeight)
        .clip(ImageCornerShape)

    // While the message is pending/uploading the drive payload does not exist yet, so a
    // HomebaseImage fetch would 404 into a broken-image triangle. Feed Coil a local source
    // instead: the crisp, full-resolution [localImagePath] (the plaintext temp file that also
    // feeds the upload) when we still hold it, else the 20px embedded tinyThumb bytes as a soft
    // fallback (e.g. a pending message restored after an app restart, when the in-memory local
    // path is gone). Coil takes both a file-path String and a ByteArray model (cf.
    // StickerCreatorSheet / VideoTrimScrubber). Once the send completes the bubble re-renders with
    // isUploading=false and swaps to HomebaseImage.
    val pendingModel: Any? = remember(localImagePath, previewThumbnail?.content, isUploading) {
        if (!isUploading) return@remember null
        localImagePath
            ?: previewThumbnail?.content?.bytes
    }

    Column(
        modifier = modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(Dimens.Message.cornerRadius))
            .clip(RoundedCornerShape(Dimens.Message.cornerRadius))
            .combinedClickable(onLongClick = onLongPress) { onOpen?.invoke(url) ?: uriHandler.openUri(url) },
    ) {
        if (descriptor.hasImage) {
            if (pendingModel != null) {
                // Coil decodes a plaintext file path or raw bytes by sniffing content, so the temp
                // file's `.dat` suffix is irrelevant.
                AsyncImage(
                    model = pendingModel,
                    contentDescription = title,
                    modifier = imageModifier,
                    contentScale = ContentScale.Crop,
                )
            } else if (isJsonPayload) {
                Box(modifier = imageModifier) {
                    previewThumbnail?.content?.bytes?.let {
                        AsyncImage(
                            model = it,
                            contentDescription = null,
                            modifier = Modifier.matchParentSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    jsonPreview?.image?.let {
                        AsyncImage(
                            model = it,
                            contentDescription = title,
                            modifier = Modifier.matchParentSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            } else {
                HomebaseImage(
                    imageData = imageData,
                    modifier = imageModifier,
                    contentScale = ContentScale.Crop,
                    contentDescription = title,
                )
            }
        }

        Column(modifier = Modifier.padding(12.dp)) {
            LinkPreviewTextContent(
                title = title,
                description = description,
                domain = domain,
            )
        }
    }
}

private class JsonLinkPreview(val preview: LinkPreview, val image: ByteArray?)

@Composable
private fun jsonLinkPreview(imageData: HomebaseImageData, url: String): JsonLinkPreview? {
    val loader = koinInject<HomebaseImageLoader>()
    return produceState<JsonLinkPreview?>(null, imageData, url) {
        value = loader.loadFullPayload(imageData)?.let { payload ->
            withContext(Dispatchers.Default) {
                linkPreviewInJsonPayload(payload.bytes.decodeToString(), url)
                    ?.let { JsonLinkPreview(it, it.imageBytes()) }
            }
        }
    }.value
}

// ─── Utility ─────────────────────────────────────────────────────────────────

private fun extractDomain(url: String): String {
    return try {
        val uri = url.lowercase()
        val host = uri.substringAfter("://").substringBefore("/")
        host.removePrefix("www.")
    } catch (e: Exception) {
        url
    }
}

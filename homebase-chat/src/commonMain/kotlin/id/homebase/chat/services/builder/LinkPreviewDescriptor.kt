package id.homebase.chat.services.builder

import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.link.LinkPreview
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64

@Serializable
data class LinkPreviewDescriptor(
        val url: String,
        val hasImage: Boolean,
        val imageWidth: Int?,
        val imageHeight: Int?,
        val description: String = "",
        val title: String = ""
)

fun PayloadDescriptor.linkPreviews(): List<LinkPreviewDescriptor>? =
    appContent()?.let { runCatching { OdinSystemSerializer.deserialize<List<LinkPreviewDescriptor>>(it) }.getOrNull() }

fun PayloadDescriptor.locationPreviews(): List<LocationPreviewDescriptor>? =
    appContent()?.let { runCatching { OdinSystemSerializer.deserialize<List<LocationPreviewDescriptor>>(it) }.getOrNull() }

/** The web writes the whole preview list as a JSON payload, its image inline as a `data:` URL. */
fun linkPreviewInJsonPayload(json: String, url: String): LinkPreview? =
    runCatching { OdinSystemSerializer.deserialize<List<LinkPreview>>(json) }.getOrNull()
        ?.let { previews -> previews.firstOrNull { it.url == url } ?: previews.firstOrNull() }

fun LinkPreview.imageBytes(): ByteArray? =
    imageUrl?.substringAfter(";base64,", "")?.takeIf { it.isNotEmpty() }
        ?.let { runCatching { Base64.decode(it) }.getOrNull() }

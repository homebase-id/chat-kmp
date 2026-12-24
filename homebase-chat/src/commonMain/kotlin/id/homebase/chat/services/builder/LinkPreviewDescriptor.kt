package id.homebase.chat.services.builder

import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.link.LinkPreview
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.util.decodeHtmlEntities
import kotlinx.serialization.Serializable

@Serializable
data class LinkPreviewDescriptor(
        val url: String,
        val hasImage: Boolean,
        val imageWidth: Int?,
        val imageHeight: Int?,
        val description: String = "",
        val title: String = ""
)

// Other senders (the web) store the server's text as is, entities and all.
fun PayloadDescriptor.linkPreviews(): List<LinkPreviewDescriptor>? =
    appContent()?.let { runCatching { OdinSystemSerializer.deserialize<List<LinkPreviewDescriptor>>(it) }.getOrNull() }
        ?.map { it.copy(title = it.title.decodeHtmlEntities(), description = it.description.decodeHtmlEntities()) }

fun PayloadDescriptor.locationPreviews(): List<LocationPreviewDescriptor>? =
    appContent()?.let { runCatching { OdinSystemSerializer.deserialize<List<LocationPreviewDescriptor>>(it) }.getOrNull() }

/** The web writes the whole preview list as a JSON payload, its image inline as a `data:` URL. */
fun linkPreviewInJsonPayload(json: String, url: String): LinkPreview? =
    runCatching { OdinSystemSerializer.deserialize<List<LinkPreview>>(json) }.getOrNull()
        ?.let { previews -> previews.firstOrNull { it.url == url } ?: previews.firstOrNull() }
        ?.let { it.copy(title = it.title.decodeHtmlEntities(), description = it.description.decodeHtmlEntities()) }

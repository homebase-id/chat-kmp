package id.homebase.api.client.link

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64

@Serializable
@Immutable
data class LinkPreview(
    val title: String = "",
    val url: String,
    val description: String = "",
    val imageUrl: String?,
    val imageHeight: Int?,
    val imageWidth: Int?,
) {
    fun getThumbUrl(): String {
        return ""
    }
}

fun LinkPreview.imageBytes(): ByteArray? = imageUrl?.let(::dataUriBytes)

fun dataUriBytes(uri: String): ByteArray? =
    uri.takeIf { it.startsWith("data:") && ";base64," in it }?.substringAfter(";base64,")?.let {
        try {
            Base64.decode(it).takeIf { bytes -> bytes.isNotEmpty() }
        } catch (e: IllegalArgumentException) {
            null
        }
    }

package id.homebase.chat.services

import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.drives.files.RichText
import id.homebase.api.client.drives.files.richTextToMarkdown
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlin.uuid.Uuid

/** Data class representing chat message homebaseFile.AppData (parsed from JSON) */
@Serializable
data class MessageAppData(
    @Transient val replyId: Uuid? = null, // OBSOLETE - needed for old data
    val replyPreview: ReplyPreview? = null,

    /** Content of the message - can be a simple string or rich text */
    val message: JsonElement = JsonPrimitive(""),

    // Where is the urlPreview?
    /** Delivery status of the message (as int value) */
    val deliveryStatus: Int = ChatDeliveryStatus.Sent.value,

    /** Whether the message has been edited */
    val isEdited: Boolean = false,

    /** The version of the MessageAppData stored
     * When version is null, the message field's content is likely rich-text coming
     *  from the older homebase apps (web and react-native)
     * When the version == 1, the message field's content is mark down
     */
    val version: Int? = null,

    /** [sourceHashes] as sent; any shape, so one another client wrote wrong never fails the message. */
    @SerialName("sh") val sourceHashesJson: JsonElement? = null,
) {

    /** Payload key → source hash of each photo and video (UPLOADS.md section 3.8); an entry that isn't one is skipped. */
    val sourceHashes: Map<String, Uuid> get() = sourceHashesOf(sourceHashesJson)

    companion object {
        fun sourceHashesOf(json: JsonElement?): Map<String, Uuid> =
            (json as? JsonObject).orEmpty().mapNotNull { (key, value) ->
                (value as? JsonPrimitive)?.takeIf { it.isString }?.let { Uuid.parseOrNull(it.content) }?.let { key to it }
            }.toMap()

        fun sourceHashesJson(hashes: Map<String, Uuid>): JsonElement? =
            hashes.ifEmpty { null }?.let { JsonObject(it.mapValues { (_, hash) -> JsonPrimitive(hash.toString()) }) }

        /** A message's own [content] with [hashes] added to its hashes; null when the header would no longer fit. */
        fun contentWithSourceHashes(content: String, hashes: Map<String, Uuid>): String? {
            val data = OdinSystemSerializer.deserialize<MessageAppData>(content)
            return OdinSystemSerializer.serialize(data.copy(sourceHashesJson = sourceHashesJson(data.sourceHashes + hashes)))
                .takeIf(HomebaseProtocol::fitsHeaderContent)
        }
    }

    fun getMessage(): String {
        return when (message) {
            is JsonPrimitive -> message.content
            is JsonArray -> {
                try {
                    richTextToMarkdown(OdinSystemSerializer.json.decodeFromJsonElement<RichText>(message))
                } catch (e: Exception) {
                    ""
                }
            }

            else -> ""
        }
    }
}

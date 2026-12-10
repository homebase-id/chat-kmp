package id.homebase.chat.moments

import id.homebase.api.HomebaseProtocol
import id.homebase.api.util.codePointCount
import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.MessageAppData
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlin.uuid.Uuid

/** Wire format of a moment message (dataType 221); ADDING_TYPED_MESSAGE_KIND.md, "Moment". */
@Serializable
data class MomentDescriptor(
    val schemaVersion: Int = 1,
    val description: String? = null,
    /** The marked message's uniqueId; null when this message carries the photos itself. */
    val target: Uuid? = null,
    /** The target's chosen payloads; null is all its photos and videos. */
    val keys: List<String>? = null,
    @SerialName("sh") val sourceHashesJson: JsonElement? = null,
) {
    val sourceHashes: Map<String, Uuid> get() = MessageAppData.sourceHashesOf(sourceHashesJson)

    val isMarkedAfterwards: Boolean get() = target != null

    fun isValid(): Boolean =
        (description?.codePointCount() ?: 0) <= MAX_DESCRIPTION_CODEPOINTS &&
            (keys == null || target != null) &&
            keys.orEmpty().let { it.size <= MAX_ITEMS && it.none(String::isBlank) } &&
            sourceHashes.size <= MAX_ITEMS

    fun summaryLine(): String = description?.ifBlank { null } ?: LABEL

    companion object {
        const val LABEL = "Moment"
        const val MAX_DESCRIPTION_CODEPOINTS = 280
        const val MAX_ITEMS = HomebaseProtocol.MaxPayloadsPerFile

        fun shared(description: String, sourceHashes: Map<String, Uuid>) = MomentDescriptor(
            description = description.trim().ifEmpty { null }?.truncateToCodePoints(MAX_DESCRIPTION_CODEPOINTS),
            sourceHashesJson = MessageAppData.sourceHashesJson(sourceHashes),
        )

        fun marking(target: MessageUiModel, keys: List<String>?): MomentDescriptor {
            val hashes = target.messageAppData.sourceHashes
            return MomentDescriptor(
                target = target.id,
                keys = keys,
                sourceHashesJson = MessageAppData.sourceHashesJson(if (keys == null) hashes else hashes.filterKeys { it in keys }),
            )
        }
    }
}

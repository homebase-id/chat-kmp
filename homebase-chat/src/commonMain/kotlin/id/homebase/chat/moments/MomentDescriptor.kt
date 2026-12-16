package id.homebase.chat.moments

import id.homebase.api.HomebaseProtocol
import id.homebase.api.serialization.OdinSystemSerializer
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
    /** Its sender took this shared moment back; the message stays as photos. */
    val retracted: Boolean? = null,
    /** The moment message this one takes [keys] (null: all) out of; honoured only from the photos' owner. */
    val retracts: Uuid? = null,
) {
    val isRetraction: Boolean get() = retracts != null
    val isShared: Boolean get() = target == null && retracts == null
    val isRetractedShare: Boolean get() = isShared && retracted == true

    val sourceHashes: Map<String, Uuid> get() = MessageAppData.sourceHashesOf(sourceHashesJson)

    fun isValid(): Boolean =
        (description?.codePointCount() ?: 0) <= MAX_DESCRIPTION_CODEPOINTS &&
            (keys == null || target != null || retracts != null) &&
            (target == null || retracts == null) &&
            (retracted == null || isShared) &&
            keys.orEmpty().let { it.size <= MAX_ITEMS && it.none(String::isBlank) } &&
            sourceHashes.size <= MAX_ITEMS

    fun narrowedTo(keys: List<String>) = copy(
        keys = keys,
        sourceHashesJson = MessageAppData.sourceHashesJson(sourceHashes.filterKeys { it in keys }),
    )

    fun withSourceHashes(hashes: Map<String, Uuid>) = copy(sourceHashesJson = MessageAppData.sourceHashesJson(sourceHashes + hashes))

    fun summaryLine(): String = description?.ifBlank { null } ?: LABEL

    companion object {
        fun contentWithSourceHashes(content: String, hashes: Map<String, Uuid>): String =
            OdinSystemSerializer.serialize(OdinSystemSerializer.deserialize<MomentDescriptor>(content).withSourceHashes(hashes))

        const val LABEL = "Moment"
        const val MAX_DESCRIPTION_CODEPOINTS = 280
        const val MAX_ITEMS = HomebaseProtocol.MaxPayloadsPerFile

        fun shared(description: String, sourceHashes: Map<String, Uuid>) = MomentDescriptor(
            description = description.toDescription(),
            sourceHashesJson = MessageAppData.sourceHashesJson(sourceHashes),
        )

        fun retracting(moment: Uuid, keys: List<String>?) = MomentDescriptor(retracts = moment, keys = keys)

        fun marking(target: MessageUiModel, keys: List<String>?, description: String? = null): MomentDescriptor {
            val hashes = target.sourceHashes()
            return MomentDescriptor(
                description = description?.toDescription(),
                target = target.id,
                keys = keys,
                sourceHashesJson = MessageAppData.sourceHashesJson(if (keys == null) hashes else hashes.filterKeys { it in keys }),
            )
        }
    }
}

internal fun String.toDescription(): String? =
    trim().ifEmpty { null }?.truncateToCodePoints(MomentDescriptor.MAX_DESCRIPTION_CODEPOINTS)

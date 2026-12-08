package id.homebase.api.client.drives.files

import kotlin.jvm.JvmInline
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * A file's archival status. Each app gives the numbers their meaning; the server gives them none. A number this app
 * doesn't name is kept as it came, so writing the header back doesn't change it.
 */
@Serializable(with = ArchivalStatusSerializer::class)
@JvmInline
value class ArchivalStatus(val value: Int) {
    companion object {
        val None = ArchivalStatus(0)
        val Archived = ArchivalStatus(1)
        val Removed = ArchivalStatus(2)
    }
}

object ArchivalStatusSerializer : KSerializer<ArchivalStatus> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("ArchivalStatus", PrimitiveKind.INT)

    override fun serialize(encoder: Encoder, value: ArchivalStatus) {
        encoder.encodeInt(value.value)
    }

    override fun deserialize(decoder: Decoder): ArchivalStatus {
        val intValue = decoder.decodeInt()
        return ArchivalStatus(intValue)
    }
}
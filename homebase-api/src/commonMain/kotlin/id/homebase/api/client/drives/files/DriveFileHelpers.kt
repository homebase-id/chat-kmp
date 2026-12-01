package id.homebase.api.client.drives.files

import id.homebase.api.serialization.OdinSystemSerializer

/** Helper functions for drive file operations. Ported from JS/TS odin-js DriveFileHelper. */
object DriveFileHelpers {

    /**
     * Parses a byte array to a typed object by deserializing as JSON. Ported from TypeScript
     * parseBytesToObject function.
     *
     * @param data The data containing bytes and content type, or null
     * @return The parsed object of type T, or null if data is null or parsing fails
     */
    inline fun <reified T> parseBytesToObject(data: BytesWithContentType?): T? {
        if (data == null) return null
        return tryJsonParse<T>(data.bytes.decodeToString())
    }

    /**
     * Attempts to parse a JSON string into the specified type. Returns null if parsing fails
     * instead of throwing an exception.
     *
     * @param json The JSON string to parse
     * @return The parsed object of type T, or null if parsing fails
     */
    inline fun <reified T> tryJsonParse(json: String): T? {
        return try {
OdinSystemSerializer.json
                    .decodeFromString<T>(json)
        } catch (e: Exception) {
            null
        }
    }
}

/** Container for bytes with their associated content type. Used for parsing response data. */
data class BytesWithContentType(val bytes: ByteArray, val contentType: String) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as BytesWithContentType

        if (!bytes.contentEquals(other.bytes)) return false
        if (contentType != other.contentType) return false

        return true
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + contentType.hashCode()
        return result
    }
}

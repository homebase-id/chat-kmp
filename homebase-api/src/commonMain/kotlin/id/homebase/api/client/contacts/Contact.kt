@file:OptIn(ExperimentalUuidApi::class, ExperimentalEncodingApi::class)

package id.homebase.api.client.contacts

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The fixed, server-shaped domain model for a contact, produced by [ContactRepository].
 *
 * [content] is the **literal** V2 server model ([ContactContent]) — the same type used to write —
 * so read and write are symmetric and there's no flatten/unflatten step to drift. The rest is the
 * file envelope the content rides on ([uniqueId], [versionTag]) plus the avatar payload reference
 * ([image]); the image is a drive payload, not part of [content].
 *
 * This is intentionally NOT a UI model. Consumers (the contact book, chat people-pickers, …) map
 * a [Contact] into whatever shape they need; pure-data helpers like
 * [ContactName.resolveDisplayName]/[ContactName.initials] are shared rather than baked in here.
 */
data class Contact(
    val uniqueId: Uuid,
    val versionTag: Uuid?,
    val content: ContactContent,
    val image: ContactImageRef? = null,
    /**
     * File identity + key needed to fetch the on-demand `ext_data` payload (see
     * [ContactRepository.loadExtData]). Null on an optimistic, not-yet-synced row written locally;
     * the authoritative row that lands via drive sync carries them.
     */
    val fileId: Uuid? = null,
    val keyHeader: KeyHeader? = null,
    /**
     * Keys of the on-demand payloads attached to this contact file (e.g. `ext_data`, `appextdata`).
     * Lets a reader skip a guaranteed-404 fetch for a payload that isn't there. Empty on an
     * optimistic, not-yet-synced row.
     */
    val payloadKeys: Set<String> = emptySet(),
)

/** Everything needed to render a stored avatar (a contact's `prfl_pic`, or the user's own photo) without a second drive read. */
data class ContactImageRef(
    val driveId: Uuid,
    val fileId: Uuid,
    val payload: PayloadDescriptor,
    val previewThumbnail: EmbeddedThumb?,
    val keyHeader: KeyHeader?,
    val isEncrypted: Boolean,
)

internal val ContactImageRef.isSvg: Boolean
    get() = payload.contentType == "image/svg+xml"

/** The IV is per-payload, the AES key is the file's. Null until the payload is decodable. */
fun ContactImageRef.payloadKeyHeader(): KeyHeader? {
    val aesKey = keyHeader?.aesKey ?: return null
    val iv = payload.iv?.bytes ?: return null
    return KeyHeader(iv = iv, aesKey = aesKey)
}

/**
 * Parses a Contacts-drive [HomebaseFile] into a [Contact], or null when there's no usable header
 * content (missing `uniqueId`/`content`, or unparseable JSON). The V2 controller always embeds the
 * content in the header (it never spills to a payload), so a null here means a malformed or
 * non-contact file — skip it. Unlike the old UI mappers this does NOT derive a display name or drop
 * odinId-less contacts; that's the consumer's choice.
 */
fun HomebaseFile.toContact(): Contact? {
    // The Contacts drive holds other files too (a contact's keys file), whose content may parse as a contact's.
    if (fileMetadata.appData.fileType != ContactsProvider.CONTACT_FILE_TYPE) return null
    val uniqueId = fileMetadata.appData.uniqueId ?: return null
    val contentJson = fileMetadata.appData.content ?: return null
    val content = runCatching {
        OdinSystemSerializer.deserialize<ContactContent>(contentJson)
    }.getOrNull() ?: return null

    val image = fileMetadata.payloads
        ?.firstOrNull { it.key == ContactsProvider.CONTACT_IMAGE_PAYLOAD_KEY }
        ?.let { payload ->
            ContactImageRef(
                driveId = driveId,
                fileId = fileId,
                payload = payload,
                previewThumbnail = fileMetadata.appData.previewThumbnail,
                keyHeader = keyHeader,
                // fileMetadata.isEncrypted is cleared to false by withDecryptedContent once the
                // header is decrypted; serverFileIsEncrypted preserves what the server actually sent.
                isEncrypted = serverFileIsEncrypted,
            )
        }

    val payloadKeys = fileMetadata.payloads?.mapTo(HashSet()) { it.key } ?: emptySet()

    return Contact(
        uniqueId = uniqueId,
        versionTag = fileMetadata.versionTag,
        content = content,
        image = image,
        fileId = fileId,
        keyHeader = keyHeader,
        payloadKeys = payloadKeys,
    )
}

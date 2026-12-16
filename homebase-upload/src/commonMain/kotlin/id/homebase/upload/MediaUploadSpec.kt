package id.homebase.upload

import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.shares.ShareRequest
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.drives.upload.UploadFileMetadata
import kotlin.uuid.Uuid

/**
 * Everything [UploadService] needs to encrypt, enqueue, seed and optimistically write a
 * new-file upload. Feature-specific preparation (source resolve, HEIC convert, recipient
 * lookup, push-notification options, dependency chaining) stays in the feature and is passed
 * in here already resolved — the spec is a plain hand-off, not a place for feature logic.
 *
 * Note: [metadata] is the UNENCRYPTED metadata. When it says `isEncrypted`, [UploadService] encrypts the payloads and
 * applies `encryptContent` for the upload request; otherwise (a public post) it sends them as they are, metadata
 * stripped. The optimistic write gets the unencrypted copy. Build its
 * `previewThumbnail` from the plaintext [bundle]'s `previewThumbs` (encryption passes those
 * through unchanged), so the spec has no dependency on the encrypted result.
 */
data class MediaUploadSpec(
    val driveId: Uuid,
    val uniqueId: Uuid,
    val keyHeader: KeyHeader,
    /** Plaintext payloads; null for a header-only upload. One already encrypted (`isPreEncrypted`) is the upload's from the call on. */
    val bundle: PayloadBundle?,
    /** Unencrypted metadata; UploadService encrypts a copy for the request when it says `isEncrypted`. */
    val metadata: UploadFileMetadata,
    /** The optimistic row's metadata, when it differs from what's sent (a comment keeps its groupId locally). */
    val optimisticMetadata: UploadFileMetadata? = null,
    val transit: TransitOptions? = null,
    val dependencyUniqueId: Uuid? = null,
    val priority: Long = 1,
    val sendNow: Boolean = true,
    /**
     * true → `replaceEnqueue` (supersede a pending row, e.g. an hourly location flush or an
     * edit coalescing into a still-queued create); false → `tryEnqueue`.
     */
    val replace: Boolean = false,
    /** Recipient count recorded on the optimistic row (delivery-status display). */
    val originalRecipientCount: Int = 0,
    val fileSystemType: FileSystemType = FileSystemType.Standard,
    /** The file system the server stores the upload in, when it differs from the optimistic row's [fileSystemType]. */
    val requestFileSystemType: FileSystemType? = null,
    /** Encrypted with the key of the file it comments on, as a Comment on a SelectiveShare drive must be. */
    val withCommentedFileKey: Boolean = false,
    /** Send the create to the recipient's host (`transit.remoteTargetDrive`) instead of writing it to our own drive. */
    val overPeer: Boolean = false,
    /** Pre-minted so the caller (and the cache seed) can reference the optimistic fileId. */
    val optimisticFileId: Uuid = Uuid.random(),
    val writeOptimistic: Boolean = true,
    val seedCache: Boolean = true,
    /** Drop every thumbnail and preview, including the ones video processing generates during encryption. */
    val omitThumbnails: Boolean = false,
    /** See [UploadFileRequest.existingFileIsSuccess]. */
    val existingFileIsSuccess: Boolean = false,
    /** For an app that writes the current descriptor format ahead of the switch: seal it whatever the switch says. */
    val sealDescriptorContent: Boolean = false,
    /** Encrypted uploads only. */
    val contentHashes: ContentHashes? = null,
    /** A new file's share rows on a Private Share drive, their keys bound to [globalTransitId]. */
    val shares: List<ShareRequest>? = null,
    val globalTransitId: Uuid? = null,
    /** See [UploadFileRequest.app]. */
    val app: String? = null,
    /** Writes the source hashes found at encryption into the app's content (UPLOADS.md section 3.8). */
    val withSourceHashes: ((content: String, hashes: Map<String, Uuid>) -> String)? = null,
)

/** [this] with the hashes [sent] found that [MediaUploadSpec.bundle] didn't have written into its content. */
internal fun MediaUploadSpec.withSourceHashesOf(sent: PayloadBundle): MediaUploadSpec {
    val write = withSourceHashes ?: return this
    if (sent.sourceHashes.keys.all { it in bundle?.sourceHashes.orEmpty() }) return this
    fun UploadFileMetadata.written(): UploadFileMetadata {
        val content = appData.content ?: return this
        val written = write(content, sent.sourceHashes).takeIf(HomebaseProtocol::fitsHeaderContent) ?: return this
        return copy(appData = appData.copy(content = written))
    }
    return copy(metadata = metadata.written(), optimisticMetadata = optimisticMetadata?.written())
}

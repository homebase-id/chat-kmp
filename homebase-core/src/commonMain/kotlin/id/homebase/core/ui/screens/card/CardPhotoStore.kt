package id.homebase.core.ui.screens.card

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.core.ui.screens.profile.toAcl
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.file.fileSuffixFromBytes
import id.homebase.api.image.MediaQuality
import id.homebase.core.image.HomebaseImageData
import id.homebase.upload.MediaUploadSpec
import id.homebase.upload.MetadataPolicy
import id.homebase.upload.UploadOptions
import id.homebase.upload.UploadService
import id.homebase.upload.UploadSource
import id.homebase.upload.UserUploadBuilder
import kotlin.uuid.Uuid
import kotlinx.coroutines.coroutineScope

/** A card's own photo and a link's thumbnail (UPLOADS.md section 5): one file on the profile drive per upload, with its card's or link's access rules. */
interface CardPhotoStore {
    suspend fun upload(bytes: ByteArray, audience: CardAudience): CardOwnPhoto
    /** [acl] is the link attribute's. */
    suspend fun uploadLinkThumb(bytes: ByteArray, acl: AccessControlList): CardOwnPhoto
    suspend fun image(photo: CardOwnPhoto): HomebaseImageData?
    suspend fun bytes(photo: CardOwnPhoto): ByteArray?
    suspend fun delete(photo: CardOwnPhoto)
}

internal const val CARD_PHOTO_FILE_TYPE = 7711
internal const val CARD_PHOTO_KEY = "crd_pht0"
internal const val LINK_THUMB_FILE_TYPE = 7712
internal const val LINK_THUMB_KEY = "lnk_thm0"

internal data class CardPhotoAccess(val acl: AccessControlList, val encrypted: Boolean)

internal fun cardPhotoAccess(audience: CardAudience): CardPhotoAccess =
    CardPhotoAccess(audience.newItemAudience().toAcl(), encrypted = audience is CardAudience.Circle)

internal fun linkThumbAccess(acl: AccessControlList): CardPhotoAccess =
    CardPhotoAccess(acl, encrypted = acl.requiredSecurityGroup != ProfileVisibility.ANONYMOUS.wireValue)

/** Whether a thumbnail stored under [from] must be uploaded again for a link now under [to]. */
internal fun linkThumbAccessChanged(from: AccessControlList, to: AccessControlList): Boolean {
    fun AccessControlList.key() = requiredSecurityGroup?.lowercase() to circleIdList.orEmpty().map { it.lowercase().replace("-", "") }.toSet()
    return from.key() != to.key()
}

class DriveCardPhotoStore(
    private val uploadService: UploadService,
    private val driveUploadProvider: DriveUploadProvider,
    private val driveFileProvider: DriveFileProvider,
    private val fileOps: FileOperationsProvider,
    private val payloadReader: PayloadReader,
) : CardPhotoStore {
    private val driveId = SystemDriveConstants.profileDrive.alias

    override suspend fun upload(bytes: ByteArray, audience: CardAudience): CardOwnPhoto =
        upload(bytes, cardPhotoAccess(audience), CARD_PHOTO_KEY, CARD_PHOTO_FILE_TYPE)

    override suspend fun uploadLinkThumb(bytes: ByteArray, acl: AccessControlList): CardOwnPhoto =
        upload(bytes, linkThumbAccess(acl), LINK_THUMB_KEY, LINK_THUMB_FILE_TYPE)

    private suspend fun upload(bytes: ByteArray, access: CardPhotoAccess, key: String, fileType: Int): CardOwnPhoto = coroutineScope {
        val contentType = contentTypeFromBytes(bytes)
        val source = fileOps.writeBytesToTempFile(bytes, "card_photo_", fileSuffixFromBytes(bytes))
        try {
            val bundle = UserUploadBuilder.build(
                sources = listOf(UploadSource(path = source, contentType = contentType)),
                options = UploadOptions(quality = MediaQuality.STANDARD, metadata = MetadataPolicy.STRIP),
                fileOps = fileOps,
            ) { key }
            val uniqueId = Uuid.random()
            val prepared = uploadService.prepare(
                MediaUploadSpec(
                    driveId = driveId,
                    uniqueId = uniqueId,
                    keyHeader = if (access.encrypted) KeyHeader.newRandom16() else KeyHeader.empty(),
                    bundle = bundle,
                    metadata = UploadFileMetadata(
                        allowDistribution = false,
                        isEncrypted = access.encrypted,
                        accessControlList = access.acl,
                        appData = UploadAppFileMetaData(
                            uniqueId = uniqueId,
                            fileType = fileType,
                            previewThumbnail = bundle.previewThumbs.firstOrNull(),
                        ),
                    ),
                ),
                scope = this,
            )
            // Sent now, not queued: the card can only point at the file once the server has named it.
            val created = try {
                driveUploadProvider.uploadFile(prepared.request)
            } finally {
                prepared.discard()
            }
            CardOwnPhoto(fileId = requireNotNull(created) { "card photo upload returned nothing" }.fileId.toString(), key = key)
        } finally {
            fileOps.deleteTempFile(source)
        }
    }

    override suspend fun image(photo: CardOwnPhoto): HomebaseImageData? {
        val file = driveFileProvider.getFileHeader(driveId, Uuid.parse(photo.fileId)) ?: return null
        val descriptor = file.fileMetadata.getPayloadDescriptor(photo.key) ?: return null
        // A public photo isn't encrypted; the payload read skips decryption by the server's own header.
        val keyHeader = if (file.serverFileIsEncrypted) KeyHeader(descriptor.iv?.bytes ?: return null, file.keyHeader.aesKey) else KeyHeader.empty()
        return HomebaseImageData.from(driveId, file.fileId, descriptor, keyHeader, isEncrypted = file.serverFileIsEncrypted)
    }

    override suspend fun bytes(photo: CardOwnPhoto): ByteArray? =
        payloadReader.bytesWithServerKey(PayloadLocation.Own(driveId, Uuid.parse(photo.fileId)), photo.key)

    override suspend fun delete(photo: CardOwnPhoto) {
        driveFileProvider.hardDeleteFile(driveId, Uuid.parse(photo.fileId))
    }
}

package id.homebase.core.ui.screens.card

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.core.ui.screens.profile.toAcl
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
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

/** A card's own photo (UPLOADS.md section 5): one file on the profile drive per upload, with its card's access rules. */
interface CardPhotoStore {
    suspend fun upload(bytes: ByteArray, audience: CardAudience): CardOwnPhoto
    suspend fun image(photo: CardOwnPhoto): HomebaseImageData?
    suspend fun delete(photo: CardOwnPhoto)
}

internal const val CARD_PHOTO_FILE_TYPE = 7711
internal const val CARD_PHOTO_KEY = "crd_pht0"

internal class CardPhotoAccess(val acl: AccessControlList, val encrypted: Boolean)

internal fun cardPhotoAccess(audience: CardAudience): CardPhotoAccess =
    CardPhotoAccess(audience.newItemAudience().toAcl(), encrypted = audience is CardAudience.Circle)

class DriveCardPhotoStore(
    private val uploadService: UploadService,
    private val driveUploadProvider: DriveUploadProvider,
    private val driveFileProvider: DriveFileProvider,
    private val fileOps: FileOperationsProvider,
) : CardPhotoStore {
    private val driveId = SystemDriveConstants.profileDrive.alias

    override suspend fun upload(bytes: ByteArray, audience: CardAudience): CardOwnPhoto = coroutineScope {
        val access = cardPhotoAccess(audience)
        val contentType = contentTypeFromBytes(bytes)
        val source = fileOps.writeBytesToTempFile(bytes, "card_photo_", fileSuffixFromBytes(bytes))
        try {
            val bundle = UserUploadBuilder.build(
                sources = listOf(UploadSource(path = source, contentType = contentType)),
                options = UploadOptions(quality = MediaQuality.STANDARD, metadata = MetadataPolicy.STRIP),
                fileOps = fileOps,
            ) { CARD_PHOTO_KEY }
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
                            fileType = CARD_PHOTO_FILE_TYPE,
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
            CardOwnPhoto(fileId = requireNotNull(created) { "card photo upload returned nothing" }.fileId.toString(), key = CARD_PHOTO_KEY)
        } finally {
            fileOps.deleteTempFile(source)
        }
    }

    override suspend fun image(photo: CardOwnPhoto): HomebaseImageData? {
        return driveFileProvider.getFileHeader(driveId, Uuid.parse(photo.fileId))?.cardPhotoImage(photo.key)
    }

    override suspend fun delete(photo: CardOwnPhoto) {
        driveFileProvider.hardDeleteFile(driveId, Uuid.parse(photo.fileId))
    }
}

internal fun HomebaseFile.cardPhotoImage(key: String): HomebaseImageData? {
    val descriptor = fileMetadata.getPayloadDescriptor(key) ?: return null
    // A public photo isn't encrypted; the payload read skips decryption by the server's own header.
    val photoKey = if (serverFileIsEncrypted) KeyHeader(descriptor.iv?.bytes ?: return null, keyHeader.aesKey) else KeyHeader.empty()
    return HomebaseImageData.from(SystemDriveConstants.profileDrive.alias, fileId, descriptor, photoKey, isEncrypted = serverFileIsEncrypted)
}

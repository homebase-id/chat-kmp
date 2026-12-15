package id.homebase.core.ui.screens.card

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.file.extensionForContentType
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

internal fun cardPhotoAccess(audience: CardAudience): CardPhotoAccess = when (audience) {
    CardAudience.Public -> CardPhotoAccess(AccessControlList(requiredSecurityGroup = SecurityGroupType.Anonymous.value), encrypted = false)
    is CardAudience.Circle -> CardPhotoAccess(
        AccessControlList(requiredSecurityGroup = SecurityGroupType.Connected.value, circleIdList = listOf(audience.id)),
        encrypted = true,
    )
}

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
        val source = fileOps.writeBytesToTempFile(bytes, "card_photo_", ".${extensionForContentType(contentType)}")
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
        val file = driveFileProvider.getFileHeader(driveId, Uuid.parse(photo.fileId)) ?: return null
        val descriptor = file.fileMetadata.getPayloadDescriptor(photo.key) ?: return null
        // A public photo isn't encrypted; the payload read skips decryption by the server's own header.
        val keyHeader = if (file.serverFileIsEncrypted) KeyHeader(descriptor.iv?.bytes ?: return null, file.keyHeader.aesKey) else KeyHeader.empty()
        return HomebaseImageData.from(driveId, file.fileId, descriptor, keyHeader, isEncrypted = file.serverFileIsEncrypted)
    }

    override suspend fun delete(photo: CardOwnPhoto) {
        driveFileProvider.hardDeleteFile(driveId, Uuid.parse(photo.fileId))
    }
}

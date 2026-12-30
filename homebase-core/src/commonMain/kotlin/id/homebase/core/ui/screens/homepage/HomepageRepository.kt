package id.homebase.core.ui.screens.homepage

import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.upload.PayloadDeleteKey
import id.homebase.api.client.drives.upload.UpdateFileByFileIdRequest
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.headerOnlyUpdate
import id.homebase.api.client.drives.upload.updateUnlessChangedElsewhere
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.profile.ProfileProvider
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.api.image.MediaQuality
import id.homebase.api.youauth.AppClient
import id.homebase.core.image.HomebaseImageData
import id.homebase.upload.MediaUploadSpec
import id.homebase.upload.MetadataPolicy
import id.homebase.upload.PayloadBundle
import id.homebase.upload.UploadOptions
import id.homebase.upload.UploadService
import id.homebase.upload.UploadSource
import id.homebase.upload.UserUploadBuilder
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.Uuid
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

internal const val FAVICON_PAYLOAD_KEY = "fvcn_key"
internal const val PHOTO_PAYLOAD_KEY = "headr_key"
internal const val CONTENT_PAYLOAD_KEY = "dflt_key"

// odin-js's toGuidId of "theme_attribute", "section_not_applicable" and "homepage_drive".
internal val THEME_ATTRIBUTE_TYPE = Uuid.parse("8f7eb1c3-2fc7-2c0a-bf0c-ee09be588f26")
private val THEME_SECTION = Uuid.parse("ce23fd9d-07e1-2673-9c13-2210d5ae189b")
// The site's profile has the drive's own id.
private val HomepageDriveId = SystemDriveConstants.homePageConfigDrive.alias

/** The stored Theme attribute as it was read: [file] is null while the identity has none. */
class HomepageTheme(val file: HomebaseFile?, val attribute: JsonObject, val settings: HomepageSettings)

interface HomepageStore {
    suspend fun load(): HomepageTheme

    /** False when the attribute changed or went since [theme] was read: nothing is written then. */
    suspend fun save(theme: HomepageTheme, to: HomepageSettings): Boolean
}

/** An image this platform can't decode: sent as it is, visitors' browsers may not show it. */
class UnreadableImage(key: String) : Exception("$key can't be decoded here")

// The builder makes a preview of every image it can decode. An SVG goes as it is, and browsers draw it themselves.
internal fun List<PayloadFile>.requireReadable() =
    forEach { if (it.previewThumbnail == null && it.contentType != "image/svg+xml") throw UnreadableImage(it.key) }

/** The home page's Theme attribute on the Homepage Config drive, in the owner console's format; the server republishes the site after a write. */
class HomepageRepository(
    private val app: AppClient,
    private val uploadService: UploadService,
    private val fileOps: FileOperationsProvider,
    private val payloadReader: PayloadReader,
) : HomepageStore {
    override suspend fun load(): HomepageTheme {
        val shown = shownTheme(themeFiles(skipUnreadable = true), ::attributeOf)
        // One that only can't be read here fails the load: a save would refuse to make a second one.
        if (shown == null) themeFiles()
        val (file, attribute) = shown ?: (null to newThemeAttribute())
        return HomepageTheme(file, attribute, homepageSettings(attribute.data()) { key -> file?.homepageImage(key) })
    }

    // In the order the server publishes them (odin-core ProfilePublishService).
    private suspend fun themeFiles(skipUnreadable: Boolean = false): List<HomebaseFile> = app.query.queryBatch(
        driveId = HomepageDriveId,
        request = QueryBatchRequest(
            queryParams = FileQueryParams(
                fileType = listOf(ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE),
                tagsMatchAtLeastOne = listOf(THEME_ATTRIBUTE_TYPE),
            ),
            resultOptionsRequest = QueryBatchResultOptionsRequest(
                maxRecords = 100,
                includeMetadataHeader = true,
                ordering = QueryBatchSortOrder.NewestFirst,
                sorting = QueryBatchSortField.CreatedDate,
            ),
        ),
        skipUnreadable = skipUnreadable,
    ).searchResults.filter { it.fileState == FileState.Active }

    private suspend fun attributeOf(file: HomebaseFile): JsonObject {
        val content = file.fileMetadata.appData.content?.takeIf { it.isNotBlank() }
            ?: payloadReader.bytesWithServerKey(
                PayloadLocation.Own(HomepageDriveId, file.fileId),
                CONTENT_PAYLOAD_KEY,
                version = file.fileMetadata.getPayloadDescriptor(CONTENT_PAYLOAD_KEY)?.version,
            )?.decodeToString()
        return Json.parseToJsonElement(checkNotNull(content) { "the home page's settings file ${file.fileId} has no content" }).jsonObject
    }

    override suspend fun save(theme: HomepageTheme, to: HomepageSettings): Boolean = coroutineScope {
        // Made elsewhere meanwhile, or by an earlier save whose answer was lost: a second one would hide it.
        if (theme.file == null && themeFiles().isNotEmpty()) return@coroutineScope false
        val change = homepageChange(theme, to)
        val temps = mutableListOf<String>()
        suspend fun temp(bytes: ByteArray, suffix: String) = fileOps.writeBytesToTempFile(bytes, "homepage_", suffix).also { temps += it }
        try {
            val images = UserUploadBuilder.build(
                sources = change.images.map { (_, image) -> UploadSource(temp(image.bytes, "." + extensionForContentType(image.contentType)), image.contentType) },
                options = UploadOptions(quality = MediaQuality.STANDARD, metadata = MetadataPolicy.STRIP),
                fileOps = fileOps,
            ) { change.images[it].first }
            images.payloads.requireReadable()
            val overflow = change.overflow?.let { PayloadFile(CONTENT_PAYLOAD_KEY, temp(it.encodeToByteArray(), ".json"), contentType = "application/json") }
            val picked = images.payloads.firstOrNull { it.key == PHOTO_PAYLOAD_KEY }
            val metadata = change.metadata.let {
                if (picked == null) it else it.copy(appData = it.appData.copy(previewThumbnail = picked.previewThumbnail))
            }
            val keyHeader = if (metadata.isEncrypted) checkNotNull(theme.file).keyHeader.withNewIv() else KeyHeader.empty()
            val prepared = uploadService.prepare(
                MediaUploadSpec(
                    driveId = HomepageDriveId,
                    uniqueId = checkNotNull(metadata.appData.uniqueId),
                    keyHeader = keyHeader,
                    bundle = PayloadBundle(images.payloads + listOfNotNull(overflow), images.thumbnails, images.previewThumbs),
                    metadata = metadata,
                ),
                scope = this,
            )
            try {
                val request = prepared.request
                if (theme.file == null) {
                    checkNotNull(app.uploads.uploadFile(request)) { "creating the home page's settings returned nothing" }
                    true
                } else {
                    app.uploads.updateUnlessChangedElsewhere(
                        UpdateFileByFileIdRequest(
                            driveId = HomepageDriveId,
                            fileId = theme.file.fileId,
                            keyHeader = keyHeader.takeIf { metadata.isEncrypted },
                            instructions = headerOnlyUpdate().copy(
                                manifest = UpdateManifest.build(
                                    payloads = request.payloads,
                                    toDeletePayloads = change.removed.map(::PayloadDeleteKey),
                                    thumbnails = request.thumbnails,
                                ),
                            ),
                            metadata = request.metadata,
                            payloads = request.payloads,
                            thumbnails = request.thumbnails,
                        ),
                    )
                }
            } finally {
                prepared.discard()
            }
        } finally {
            temps.forEach { fileOps.deleteTempFile(it) }
        }
    }
}

/**
 * The one the site shows, of [files] newest first: the newest that anyone may read. With none, the lowest priority, as the
 * owner sees it, past any that can't be read.
 */
internal suspend fun shownTheme(files: List<HomebaseFile>, attributeOf: suspend (HomebaseFile) -> JsonObject): Pair<HomebaseFile, JsonObject>? {
    files.firstOrNull { it.serverMetadata.accessControlList?.requiredSecurityGroup.equals(SecurityGroupType.Anonymous.value, ignoreCase = true) }
        ?.let { return it to attributeOf(it) }
    var failure: Exception? = null
    val read = files.mapNotNull { file ->
        try {
            file to attributeOf(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = "Homepage") { "skipping the home page settings in ${file.fileId}" }
            failure = e
            null
        }
    }
    if (read.isEmpty()) failure?.let { throw it }
    return read.minByOrNull { (_, attribute) -> (attribute["priority"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE }
}

internal fun JsonObject.data(): JsonObject = this["data"] as? JsonObject ?: JsonObject(emptyMap())

/** As the owner console makes the first one. */
internal fun newThemeAttribute(id: Uuid = Uuid.random()) = JsonObject(
    mapOf(
        "id" to JsonPrimitive(id.toString()),
        "profileId" to JsonPrimitive(HomepageDriveId.toString()),
        "type" to JsonPrimitive(THEME_ATTRIBUTE_TYPE.toString()),
        "priority" to JsonPrimitive(1000),
        "sectionId" to JsonPrimitive(THEME_SECTION.toString()),
        "data" to JsonObject(mapOf("isProtected" to JsonPrimitive(true))),
    ),
)

/** [overflow]: the content when it's too big for the header. */
internal class HomepageChange(
    val metadata: UploadFileMetadata,
    val images: List<Pair<String, HomepageImage.Picked>>,
    val overflow: String?,
    val removed: List<String>,
)

internal fun homepageChange(theme: HomepageTheme, to: HomepageSettings): HomepageChange {
    val file = theme.file
    val from = theme.settings
    val content = JsonObject(theme.attribute + ("data" to theme.attribute.data().withChanges(from, to))).toString()
    val fits = HomebaseProtocol.fitsHeaderContent(content)
    val gone = listOfNotNull(
        CONTENT_PAYLOAD_KEY.takeIf { fits },
        (from.faviconImage as? HomepageImage.Stored)?.key.takeIf { to.favicon !is HomepageFavicon.Image },
        (from.photo as? HomepageImage.Stored)?.key.takeIf { to.photo == null },
    )
    val app = file?.fileMetadata?.appData
    return HomepageChange(
        metadata = UploadFileMetadata(
            allowDistribution = file?.serverMetadata?.allowDistribution ?: false,
            isEncrypted = file?.serverFileIsEncrypted ?: false,
            accessControlList = if (file == null) AccessControlList(SecurityGroupType.Anonymous.value) else file.serverMetadata.accessControlList,
            versionTag = file?.fileMetadata?.versionTag,
            appData = UploadAppFileMetaData(
                uniqueId = app?.uniqueId ?: theme.attribute.uuid("id"),
                tags = app?.tags ?: listOf("type", "sectionId", "profileId", "id").map(theme.attribute::uuid),
                fileType = ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE,
                dataType = app?.dataType,
                userDate = app?.userDate,
                groupId = if (app == null) theme.attribute.uuid("sectionId") else app.groupId,
                archivalStatus = app?.archivalStatus,
                content = content.takeIf { fits },
                previewThumbnail = app?.previewThumbnail.takeIf { to.photo != null },
            ),
        ),
        images = listOfNotNull(
            (to.photo as? HomepageImage.Picked)?.let { PHOTO_PAYLOAD_KEY to it },
            (to.faviconImage as? HomepageImage.Picked)?.let { FAVICON_PAYLOAD_KEY to it },
        ),
        overflow = content.takeIf { !fits },
        removed = gone.filter { file?.fileMetadata?.getPayloadDescriptor(it) != null },
    )
}

private fun JsonObject.uuid(key: String): Uuid = Uuid.parse(checkNotNull(text(key)) { "the home page's settings have no $key" })

internal fun HomebaseFile.homepageImage(key: String): HomebaseImageData? {
    val descriptor = fileMetadata.getPayloadDescriptor(key) ?: return null
    val imageKey = if (serverFileIsEncrypted) KeyHeader(descriptor.iv?.bytes ?: return null, keyHeader.aesKey) else KeyHeader.empty()
    return HomebaseImageData.from(driveId, fileId, descriptor, imageKey, isEncrypted = serverFileIsEncrypted)
}

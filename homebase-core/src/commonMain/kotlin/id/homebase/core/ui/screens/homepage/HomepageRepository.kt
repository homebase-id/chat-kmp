package id.homebase.core.ui.screens.homepage

import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NetworkException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.FileVersionTag
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.query.forEachPage
import id.homebase.api.client.drives.upload.PayloadDeleteKey
import id.homebase.api.client.drives.upload.UpdateFileByFileIdRequest
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.drives.upload.headerOnlyUpdate
import id.homebase.api.client.drives.upload.updateUnlessChangedElsewhere
import id.homebase.api.client.isTransientNetworkFailure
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
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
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

/** The stored Theme attribute as it was read: [file] is null while the identity has none. [siteName] is the active site's. */
class HomepageTheme(val file: HomebaseFile?, val attribute: JsonObject, val settings: HomepageSettings, val siteName: String? = null)

interface HomepageStore {
    /** What the website offers to choose from. */
    suspend fun templates(): List<HomepageTemplate>

    suspend fun load(): HomepageTheme

    /**
     * False when the attribute changed or went since [theme] was read: the homepage stays as it is then. [template] is the
     * one [to] chooses. Saved, a former free page's public files go for good.
     */
    suspend fun save(theme: HomepageTheme, to: HomepageSettings, template: HomepageTemplate?): Boolean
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
    private val httpClient: HttpClient,
) : HomepageStore {
    // A try whose answer was lost may still have made the site: the server refuses a second one with the same id.
    private val newSiteIds = mutableMapOf<String, Uuid>()

    override suspend fun templates(): List<HomepageTemplate> {
        val identity = app.session.credentials.requireActiveDomain()
        val list = try {
            val response = httpClient.get(identity.homepageTemplateUrl("templates.json"))
            if (!response.status.isSuccess()) throw NoTemplates()
            response.bodyAsText()
        } catch (e: Exception) {
            throw if (e.isTransientNetworkFailure()) NetworkException(e) else e
        }
        return homepageTemplates(list, identity)
    }

    override suspend fun load(): HomepageTheme {
        val shown = shownTheme(themeFiles(skipUnreadable = true), ::attributeOf)
        // One that only can't be read here fails the load: a save would refuse to make a second one.
        if (shown == null) themeFiles()
        val (file, attribute) = shown ?: (null to newThemeAttribute())
        val active = attribute.data().activeSiteId()?.let { id -> ownSites().firstOrNull { it.file.fileId == id } }
        val settings = homepageSettings(attribute.data(), active?.template) { key -> file?.homepageImage(key) }
        return HomepageTheme(file, attribute, settings, active?.name)
    }

    /** The newest first, by their headers. */
    private suspend fun ownSites(): List<OwnSite> = filesOf(SITE_FILE_TYPE).mapNotNull(::ownSite)

    private suspend fun filesOf(vararg types: Int): List<HomebaseFile> {
        val files = mutableListOf<HomebaseFile>()
        app.query.forEachPage(
            driveId = HomepageDriveId,
            params = FileQueryParams(fileType = types.toList()),
            options = QueryBatchResultOptionsRequest(
                maxRecords = DriveFileHttpProvider.FILE_BATCH,
                includeMetadataHeader = true,
                ordering = QueryBatchSortOrder.NewestFirst,
                sorting = QueryBatchSortField.CreatedDate,
            ),
            skipUnreadable = true,
        ) { page -> files.addAll(page.searchResults.filter { it.fileState == FileState.Active }); true }
        return files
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
        val content = file.fileMetadata.appData.content?.takeIf { it.isNotBlank() } ?: contentPayload(file)
        return Json.parseToJsonElement(checkNotNull(content) { "the home page's settings file ${file.fileId} has no content" }).jsonObject
    }

    private suspend fun contentPayload(file: HomebaseFile): String? = payloadReader.bytesWithServerKey(
        PayloadLocation.Own(HomepageDriveId, file.fileId),
        CONTENT_PAYLOAD_KEY,
        version = file.fileMetadata.getPayloadDescriptor(CONTENT_PAYLOAD_KEY)?.version,
    )?.decodeToString()

    override suspend fun save(theme: HomepageTheme, to: HomepageSettings, template: HomepageTemplate?): Boolean {
        // Made elsewhere meanwhile, or by an earlier save whose answer was lost: a second one would hide it.
        if (theme.file == null && themeFiles().isNotEmpty()) return false
        val site = if (to.choice is HomepageChoice.Template && to.choice != theme.settings.choice) siteFrom(checkNotNull(template)) else null
        if (!saveTheme(theme, homepageChange(theme, to, site))) return false
        deleteFormerPage()
        return true
    }

    /** The owner's own site made from [template], as it is now; made here when there is none. */
    private suspend fun siteFrom(template: HomepageTemplate): ActiveSite {
        val own = ownSites().firstOrNull { it.template == template.id }
        val site = if (own == null) template.site else siteIn(own.file)
        if (site == null || !site.hasPages()) throw UnusableSite("the site ${own?.file?.fileId} from the template ${template.id}")
        return ActiveSite(own?.file?.fileId ?: create(newSite(template, newSiteIds.getOrPut(template.id) { Uuid.random() })), site)
    }

    private suspend fun siteIn(file: HomebaseFile): JsonObject? {
        val isLarge = file.fileMetadata.getPayloadDescriptor(CONTENT_PAYLOAD_KEY) != null
        val content = if (isLarge) contentPayload(file) else file.fileMetadata.appData.content
        return content?.let { Json.parseToJsonElement(it).jsonObject["site"] as? JsonObject }
    }

    private suspend fun create(site: NewSite): Uuid = withTempFiles { temp ->
        val payloads = listOfNotNull(site.overflow?.let { jsonPayload(temp(it.encodeToByteArray(), ".json")) })
        send(site.metadata, KeyHeader.newRandom16(), PayloadBundle(payloads, emptyList(), emptyList())) { request ->
            checkNotNull(app.uploads.uploadFile(request)) { "creating the site returned nothing" }.fileId
        }
    }

    private suspend fun saveTheme(theme: HomepageTheme, change: HomepageChange): Boolean = withTempFiles { temp ->
        val images = UserUploadBuilder.build(
            sources = change.images.map { (_, image) -> UploadSource(temp(image.bytes, "." + extensionForContentType(image.contentType)), image.contentType) },
            options = UploadOptions(quality = MediaQuality.STANDARD, metadata = MetadataPolicy.STRIP),
            fileOps = fileOps,
        ) { change.images[it].first }
        images.payloads.requireReadable()
        val overflow = change.overflow?.let { jsonPayload(temp(it.encodeToByteArray(), ".json")) }
        val picked = images.payloads.firstOrNull { it.key == PHOTO_PAYLOAD_KEY }
        val metadata = change.metadata.let {
            if (picked == null) it else it.copy(appData = it.appData.copy(previewThumbnail = picked.previewThumbnail))
        }
        val keyHeader = if (metadata.isEncrypted) checkNotNull(theme.file).keyHeader.withNewIv() else KeyHeader.empty()
        send(metadata, keyHeader, PayloadBundle(images.payloads + listOfNotNull(overflow), images.thumbnails, images.previewThumbs)) { request ->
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
        }
    }

    private fun jsonPayload(path: String) = PayloadFile(CONTENT_PAYLOAD_KEY, path, contentType = "application/json")

    private suspend fun <T> withTempFiles(use: suspend (temp: suspend (bytes: ByteArray, suffix: String) -> String) -> T): T {
        val temps = mutableListOf<String>()
        try {
            return use { bytes, suffix -> fileOps.writeBytesToTempFile(bytes, "homepage_", suffix).also { temps += it } }
        } finally {
            temps.forEach { fileOps.deleteTempFile(it) }
        }
    }

    private suspend fun <T> send(metadata: UploadFileMetadata, keyHeader: KeyHeader, bundle: PayloadBundle, send: suspend (UploadFileRequest) -> T): T =
        coroutineScope {
            val uniqueId = checkNotNull(metadata.appData.uniqueId)
            val prepared = uploadService.prepare(MediaUploadSpec(HomepageDriveId, uniqueId, keyHeader, bundle, metadata), scope = this)
            try {
                send(prepared.request)
            } finally {
                prepared.discard()
            }
        }

    /** Deletes for good what a former free page left open to anyone. The save stands when this fails, and the next one tries again. */
    private suspend fun deleteFormerPage() {
        try {
            val files = filesOf(PUBLIC_PAGE_FILE_TYPE, PUBLIC_PAGE_ASSET_FILE_TYPE)
            if (files.isEmpty()) return
            // Read after the list: a page made public since isn't in it, so one in use is never taken for a former one.
            val (_, settings) = checkNotNull(shownTheme(themeFiles(), ::attributeOf)) { "the home page's settings are gone" }
            if (settings.data().namesFreePage()) return
            files.mapNotNull { file -> file.fileMetadata.versionTag?.let { FileVersionTag(file.fileId, it) } }
                .chunked(DriveFileHttpProvider.FILE_BATCH)
                .forEach { batch ->
                    val kept = app.fileHttp.hardDeleteFiles(HomepageDriveId, batch).results
                        .filter { it.errorCode != null && it.errorCode != OdinClientErrorCode.FileNotFound }
                    if (kept.isNotEmpty()) Logger.w(tag = "Homepage") { "a former page's public files weren't deleted: $kept" }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = "Homepage") { "deleting a former page's public files failed" }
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

internal fun homepageChange(theme: HomepageTheme, to: HomepageSettings, site: ActiveSite? = null): HomepageChange {
    val file = theme.file
    val from = theme.settings
    val content = JsonObject(theme.attribute + ("data" to theme.attribute.data().withChanges(from, to, site))).toString()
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

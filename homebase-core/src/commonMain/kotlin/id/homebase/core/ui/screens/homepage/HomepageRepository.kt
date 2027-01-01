package id.homebase.core.ui.screens.homepage

import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.appDataFailedToDecrypt
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.files.fileVersionTag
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
import id.homebase.api.client.identity.PublicWebsiteReader
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.profile.ProfileProvider
import id.homebase.api.client.serverAnswer
import id.homebase.api.common.time.UnixTimeUtc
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
import kotlin.time.Duration.Companion.hours
import kotlin.uuid.Uuid
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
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
class HomepageTheme(val file: HomebaseFile?, val attribute: JsonObject, val settings: HomepageSettings, val siteName: String? = null) {
    val isFreePage: Boolean get() = attribute.data().namesFreePage()
}

enum class HomepageSaveResult {
    Saved,

    /** Saved, but a former free page may still be open to anyone. */
    FormerPageLeft,

    /** Not saved: the settings changed or went since they were read, and the homepage stays as it is. */
    ChangedElsewhere,
}

/** The save failed with [cause] and may have landed all the same: a former free page may still be open to anyone. */
class FormerPageMayBeLeft(override val cause: Exception) : Exception(cause)

interface HomepageStore {
    suspend fun templates(): List<HomepageTemplate>

    suspend fun load(): HomepageTheme

    /** [template] is the one [to] chooses. Saved, a former free page's public files go for good. */
    suspend fun save(theme: HomepageTheme, to: HomepageSettings, template: HomepageTemplate?): HomepageSaveResult

    /**
     * Deletes for good what a save before [theme] was read couldn't: one whose answer was lost, or whose own clean-up
     * failed. False when a former free page may still be open to anyone.
     */
    suspend fun deleteFormerPage(theme: HomepageTheme): Boolean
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
    private val website: PublicWebsiteReader,
) : HomepageStore {
    // A try whose answer was lost may still have made the site: the server refuses a second one with the same id.
    private val newSiteIds = mutableMapOf<String, Uuid>()

    override suspend fun templates(): List<HomepageTemplate> {
        val identity = app.session.credentials.requireActiveDomain()
        val list = website.text(identity.homepageTemplateUrl("templates.json")) ?: throw NoTemplates()
        return homepageTemplates(list, identity)
    }

    override suspend fun load(): HomepageTheme {
        val shown = shownTheme(themeFiles(skipUnreadable = true), ::attributeOf)
        // One that only can't be read here fails the load: a save would refuse to make a second one.
        if (shown == null) themeFiles()
        val (file, attribute) = shown ?: (null to newThemeAttribute())
        val active = attribute.data().activeSiteId()?.let { siteFile(it) }?.let(::ownSite)
        val settings = homepageSettings(attribute.data(), active?.template) { key -> file?.homepageImage(key) }
        return HomepageTheme(file, attribute, settings, active?.name)
    }

    private suspend fun siteFile(fileId: Uuid): HomebaseFile? = try {
        app.files.getFileHeader(HomepageDriveId, fileId)?.takeIf { it.fileState == FileState.Active && it.fileMetadata.appData.fileType == SITE_FILE_TYPE }
    } catch (e: Exception) {
        // Only its name is missed: the settings hold a copy of the site.
        if (e !is FileDecryptionException && e !is SerializationException) throw e
        Logger.w(throwable = e, tag = "Homepage") { "the active site's file $fileId can't be opened" }
        null
    }

    private suspend fun siteFiles(skipUnreadable: Boolean) = filesOf(FileQueryParams(fileType = listOf(SITE_FILE_TYPE)), skipUnreadable)

    private suspend fun themeFiles(skipUnreadable: Boolean = false): List<HomebaseFile> = filesOf(
        FileQueryParams(fileType = listOf(ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE), tagsMatchAtLeastOne = listOf(THEME_ATTRIBUTE_TYPE)),
        skipUnreadable,
    )

    // In the order the server publishes the settings (odin-core ProfilePublishService).
    private suspend fun filesOf(
        params: FileQueryParams,
        skipUnreadable: Boolean,
        keep: (HomebaseFile, now: UnixTimeUtc) -> Boolean = { _, _ -> true },
    ): List<HomebaseFile> {
        val files = mutableListOf<HomebaseFile>()
        app.query.forEachPage(
            driveId = HomepageDriveId,
            params = params,
            options = QueryBatchResultOptionsRequest(
                maxRecords = DriveFileHttpProvider.FILE_BATCH,
                includeMetadataHeader = true,
                ordering = QueryBatchSortOrder.NewestFirst,
                sorting = QueryBatchSortField.CreatedDate,
            ),
            skipUnreadable = skipUnreadable,
        ) { page -> files.addAll(page.searchResults.filter { it.fileState == FileState.Active && keep(it, page.queryTime) }); true }
        return files
    }

    private suspend fun attributeOf(file: HomebaseFile): JsonObject {
        // Its content is a placeholder then, which reads as settings with nothing in them.
        check(!file.appDataFailedToDecrypt()) { "the home page's settings in ${file.fileId} can't be decrypted" }
        val content = file.fileMetadata.appData.content?.takeIf { it.isNotBlank() } ?: contentPayload(file)
        return Json.parseToJsonElement(checkNotNull(content) { "the home page's settings file ${file.fileId} has no content" }).jsonObject
    }

    private suspend fun contentPayload(file: HomebaseFile): String? = payloadReader.bytesWithServerKey(
        PayloadLocation.Own(HomepageDriveId, file.fileId),
        CONTENT_PAYLOAD_KEY,
        version = file.fileMetadata.getPayloadDescriptor(CONTENT_PAYLOAD_KEY)?.version,
    )?.decodeToString()

    override suspend fun save(theme: HomepageTheme, to: HomepageSettings, template: HomepageTemplate?): HomepageSaveResult {
        // Made elsewhere meanwhile, or by an earlier save whose answer was lost: a second one would hide it.
        if (theme.file == null && themeFiles().isNotEmpty()) return HomepageSaveResult.ChangedElsewhere
        val chosen = (to.choice as? HomepageChoice.Template)?.takeIf { it != theme.settings.choice }
        val site = chosen?.let {
            require(template != null && template.id == it.id) { "the template ${template?.id} isn't the chosen ${it.id}" }
            siteFrom(template, stored = theme.attribute.data().activeSiteId())
        }
        val hadFreePage = theme.isFreePage
        val replacesFreePage = hadFreePage && site != null
        val isSaved = try {
            saveTheme(theme.file, homepageChange(theme, to, site))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val isRefused = e.serverAnswer()?.status in 400..499
            if (replacesFreePage && !isRefused && !deletePublicFiles(replacedFreePage = true, canStillLand = true)) throw FormerPageMayBeLeft(e)
            throw e
        }
        if (!isSaved) return HomepageSaveResult.ChangedElsewhere
        // Still the free page that was there: nothing of it may go.
        val isClean = (hadFreePage && !replacesFreePage) || deletePublicFiles(replacesFreePage)
        return if (isClean) HomepageSaveResult.Saved else HomepageSaveResult.FormerPageLeft
    }

    override suspend fun deleteFormerPage(theme: HomepageTheme): Boolean =
        theme.isFreePage || deletePublicFiles(replacedFreePage = false)

    /** The owner's own site made from [template], as it is now; made here when there is none. */
    private suspend fun siteFrom(template: HomepageTemplate, stored: Uuid?): ActiveSite {
        val files = try {
            siteFiles(skipUnreadable = true)
        } catch (e: FileDecryptionException) {
            throw UnreadableSites(e)
        }
        val sites = files.mapNotNull(::ownSite)
        val made = sites.filter { it.template == template.id }.map { it.file }
        val own = made.firstOrNull { it.fileId == stored } ?: made.firstOrNull()
        if (own == null) {
            if (sites.size < files.size) throw UnreadableSites()
            try {
                siteFiles(skipUnreadable = false)
            } catch (e: FileDecryptionException) {
                throw UnreadableSites(e)
            }
            val site = template.site.orUnusable("the template ${template.id}")
            return ActiveSite(create(template), site)
        }
        val isLarge = own.fileMetadata.getPayloadDescriptor(CONTENT_PAYLOAD_KEY) != null
        val content = if (isLarge) contentPayload(own) else own.fileMetadata.appData.content
        val site = try {
            content?.let(::siteIn)
        } catch (e: IllegalArgumentException) {
            throw UnusableSite("the site ${own.fileId}", e)
        }
        return ActiveSite(own.fileId, site.orUnusable("the site ${own.fileId}"))
    }

    private suspend fun create(template: HomepageTemplate): Uuid {
        val site = newSite(template, newSiteIds.getOrPut(template.id) { Uuid.random() })
        return write(site, KeyHeader.newRandom16()) { checkNotNull(app.uploads.uploadFile(it)) { "creating the site returned nothing" }.fileId }
    }

    private suspend fun saveTheme(file: HomebaseFile?, change: HomepageChange): Boolean {
        val keyHeader = if (change.metadata.isEncrypted) checkNotNull(file).keyHeader.withNewIv() else KeyHeader.empty()
        return write(change, keyHeader) { request ->
            if (file == null) {
                checkNotNull(app.uploads.uploadFile(request)) { "creating the home page's settings returned nothing" }
                true
            } else {
                app.uploads.updateUnlessChangedElsewhere(
                    UpdateFileByFileIdRequest(
                        driveId = HomepageDriveId,
                        fileId = file.fileId,
                        keyHeader = keyHeader.takeIf { change.metadata.isEncrypted },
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

    /** Has [send] send [change], and cleans up after it. */
    private suspend fun <T> write(change: HomepageChange, keyHeader: KeyHeader, send: suspend (UploadFileRequest) -> T): T = coroutineScope {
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
                send(prepared.request)
            } finally {
                prepared.discard()
            }
        } finally {
            temps.forEach { fileOps.deleteTempFile(it) }
        }
    }

    /**
     * Deletes what is public while the settings name no free page. False when some of it stays, or when a save has just
     * [replacedFreePage] and this can't tell, as when it [canStillLand]; another failure is only logged, as there may
     * never have been a free page.
     */
    private suspend fun deletePublicFiles(replacedFreePage: Boolean, canStillLand: Boolean = false): Boolean {
        var mayBeLeft = replacedFreePage
        try {
            val files = filesOf(FileQueryParams(fileType = listOf(PUBLIC_PAGE_FILE_TYPE, PUBLIC_PAGE_ASSET_FILE_TYPE)), skipUnreadable = true) { file, now ->
                // A newer one can be of a page that another device is just making active.
                replacedFreePage || now.milliseconds - file.fileMetadata.created.milliseconds >= 1.hours.inWholeMilliseconds
            }
            mayBeLeft = files.isNotEmpty()
            if (!mayBeLeft) return true
            // Read after the list: a page made public since isn't in it, so one in use is never taken for a former one.
            val (_, settings) = checkNotNull(shownTheme(themeFiles(), ::attributeOf)) { "the home page's settings are gone" }
            if (settings.data().namesFreePage()) return !canStillLand
            val (versioned, unversioned) = files.partition { it.fileVersionTag() != null }
            val refused = versioned.mapNotNull { it.fileVersionTag() }
                .chunked(DriveFileHttpProvider.FILE_BATCH)
                .flatMap { app.fileHttp.hardDeleteFiles(HomepageDriveId, it).results }
                .filter { it.errorCode != null && it.errorCode != OdinClientErrorCode.FileNotFound }
            mayBeLeft = refused.isNotEmpty() || unversioned.isNotEmpty()
            if (mayBeLeft) Logger.w(tag = "Homepage") { "a former page's public files weren't deleted: $refused, without a version: ${unversioned.map { it.fileId }}" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = "Homepage") { "deleting a former page's public files failed" }
        }
        return !mayBeLeft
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

/** What a write sends of a file. [overflow]: the content when it's too big for the header. */
internal class HomepageChange(
    val metadata: UploadFileMetadata,
    val overflow: String?,
    val images: List<Pair<String, HomepageImage.Picked>> = emptyList(),
    val removed: List<String> = emptyList(),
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

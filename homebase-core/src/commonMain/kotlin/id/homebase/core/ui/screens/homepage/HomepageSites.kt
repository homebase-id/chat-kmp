package id.homebase.core.ui.screens.homepage

import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.appDataFailedToDecrypt
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

// The homepage's sites as odin-js stores them (public-app, SITES-STORED.md).
internal const val SITE_FILE_TYPE = 7310
internal const val PUBLIC_PAGE_FILE_TYPE = 7311
internal const val PUBLIC_PAGE_ASSET_FILE_TYPE = 7313

/** A site that can't be read, or has no pages: it would take the homepage down. */
class UnusableSite(what: String, cause: Throwable? = null) : Exception("$what can't be read or has no pages", cause)

/** One of the owner's sites can't be read, and it may be the one that is needed: another one would be a second copy. */
class UnreadableSites(cause: Throwable? = null) : Exception("an own site can't be read", cause)

/** The site the settings make active: a copy of it is what visitors get. */
internal class ActiveSite(val fileId: Uuid, val site: JsonObject)

/** One of the owner's sites; [template] is the one it was made from. */
internal class OwnSite(val file: HomebaseFile, val name: String?, val template: String?)

internal fun ownSite(file: HomebaseFile): OwnSite? {
    if (file.appDataFailedToDecrypt()) return null
    val content = try {
        Json.parseToJsonElement(file.fileMetadata.appData.content.orEmpty()).jsonObject
    } catch (e: IllegalArgumentException) {
        return null
    }
    // A site with a kind is a free page: HTML, not blocks.
    return OwnSite(file, content.text("name")?.takeIf { it.isNotBlank() }, content.text("template").takeIf { "kind" !in content })
}

internal fun newSite(template: HomepageTemplate, uniqueId: Uuid): HomepageChange {
    val site = mapOf("site" to template.site)
    val info = mapOf("name" to JsonPrimitive(template.name), "template" to JsonPrimitive(template.id))
    val whole = JsonObject(info + site).toString()
    val fits = HomebaseProtocol.fitsHeaderContent(whole)
    return HomepageChange(
        metadata = UploadFileMetadata(
            allowDistribution = false,
            isEncrypted = true,
            accessControlList = AccessControlList(SecurityGroupType.Owner.value),
            appData = UploadAppFileMetaData(uniqueId = uniqueId, fileType = SITE_FILE_TYPE, content = if (fits) whole else JsonObject(info).toString()),
        ),
        overflow = JsonObject(site).toString().takeIf { !fits },
    )
}

/** The site in a file's [content], of its header or its payload. */
internal fun siteIn(content: String): JsonObject? = Json.parseToJsonElement(content).jsonObject["site"] as? JsonObject

internal fun JsonObject?.orUnusable(what: String): JsonObject = this?.takeIf { it.hasPages() } ?: throw UnusableSite(what)

internal fun JsonObject.hasPages(): Boolean = !(this["pages"] as? JsonArray).isNullOrEmpty()

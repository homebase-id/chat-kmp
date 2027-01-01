package id.homebase.core.ui.screens.homepage

import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.common.OdinId
import io.ktor.http.encodeURLParameter
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

// The homepage's sites as odin-js stores them (public-app, SITES-STORED.md).
internal const val SITE_FILE_TYPE = 7310
internal const val PUBLIC_PAGE_FILE_TYPE = 7311
internal const val PUBLIC_PAGE_ASSET_FILE_TYPE = 7313

/** What visitors get. */
sealed interface HomepageChoice {
    data object Off : HomepageChoice

    /** The owner's site made from the template with this [id], which the website may not offer. */
    data class Template(val id: String) : HomepageChoice

    /** One of the older layouts, or a site that wasn't made from a template. */
    data object Other : HomepageChoice
}

/** A page the website offers to start from. [site] goes on as it came: only the website knows what is in it. */
data class HomepageTemplate(val id: String, val name: String, val pictureUrl: String, val site: JsonObject)

/** The website's answer isn't a list of templates. */
class NoTemplates(cause: Throwable? = null) : Exception("the website sent no list of templates", cause)

/** A site that can't be read, or has no pages: it would take the homepage down. */
class UnusableSite(what: String) : Exception("$what can't be read or has no pages")

@Serializable
private class ListedTemplate(val id: String, val name: String, val picture: String, val site: JsonObject, val example: Boolean = false)

private val ListJson = Json { ignoreUnknownKeys = true }

internal fun OdinId.homepageTemplateUrl(file: String): String = "https://$domainName/homepage-templates/$file"

/** The website with the template [id] and the owner's own content; for the owner it opens while the homepage is off too. */
internal fun OdinId.homepagePreviewUrl(id: String): String = "https://$domainName/home-preview?site=${id.encodeURLParameter()}"

/** The templates in [list] to choose from: an example is full of made-up text, and the app can't edit it. */
internal fun homepageTemplates(list: String, identity: OdinId): List<HomepageTemplate> = try {
    ListJson.decodeFromString<List<ListedTemplate>>(list)
} catch (e: SerializationException) {
    throw NoTemplates(e)
}.filterNot { it.example }.map { HomepageTemplate(it.id, it.name, identity.homepageTemplateUrl(it.picture), it.site) }

/** The site the settings make active: a copy of it is what visitors get. */
internal class ActiveSite(val fileId: Uuid, val site: JsonObject)

internal fun JsonObject.hasPages(): Boolean = !(this["pages"] as? JsonArray).isNullOrEmpty()

/** One of the owner's sites; [template] is the one it was made from. */
internal class OwnSite(val file: HomebaseFile, val name: String?, val template: String?)

/** Null when its header says nothing readable. */
internal fun ownSite(file: HomebaseFile): OwnSite? {
    val content = try {
        Json.parseToJsonElement(file.fileMetadata.appData.content.orEmpty()).jsonObject
    } catch (e: IllegalArgumentException) {
        return null
    }
    // A site with a kind is a free page: HTML, not blocks.
    return OwnSite(file, content.text("name")?.takeIf { it.isNotBlank() }, content.text("template").takeIf { "kind" !in content })
}

/** [overflow]: the site when it's too big for the header. */
internal class NewSite(val metadata: UploadFileMetadata, val overflow: String?)

internal fun newSite(template: HomepageTemplate, uniqueId: Uuid): NewSite {
    val site = mapOf("site" to template.site)
    val info = mapOf("name" to JsonPrimitive(template.name), "template" to JsonPrimitive(template.id))
    val whole = JsonObject(info + site).toString()
    val fits = HomebaseProtocol.fitsHeaderContent(whole)
    return NewSite(
        metadata = UploadFileMetadata(
            allowDistribution = false,
            isEncrypted = true,
            accessControlList = AccessControlList(SecurityGroupType.Owner.value),
            appData = UploadAppFileMetaData(uniqueId = uniqueId, fileType = SITE_FILE_TYPE, content = if (fits) whole else JsonObject(info).toString()),
        ),
        overflow = JsonObject(site).toString().takeIf { !fits },
    )
}

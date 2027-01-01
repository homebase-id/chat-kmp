package id.homebase.core.ui.screens.homepage

import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** A page the website offers to start from. [site] goes on as it came: only the website knows what is in it. */
data class HomepageTemplate(val id: String, val name: String, val pictureUrl: String, val coverPhoto: Boolean, val site: JsonObject)

/** The website's answer has no template to choose. */
class NoTemplates(cause: Throwable? = null) : Exception("the website sent no list of templates", cause)

@Serializable
private class ListedTemplate(
    val id: String,
    val name: String,
    val picture: String,
    val site: JsonObject,
    val example: Boolean = false,
    val coverPhoto: Boolean = false,
)

private val ListJson = Json { ignoreUnknownKeys = true }

/** Without view=site the site sends its signed-in owner to the console. */
internal fun OdinId.homepageSiteUrl(): String = "https://$domainName/?view=site"

/** The website with the template [id] and the owner's own content; for the owner it opens while the homepage is off too. */
internal fun OdinId.homepagePreviewUrl(id: String): String = "https://$domainName/home-preview?site=${id.encodeURLParameter()}"

internal fun OdinId.homepageTemplateUrl(file: String): String = "https://$domainName/homepage-templates/$file"

/** The templates in [list] to choose from: an example is full of made-up text, and the app can't edit it. */
internal fun homepageTemplates(list: String, identity: OdinId): List<HomepageTemplate> {
    val entries = try {
        Json.parseToJsonElement(list) as? JsonArray
    } catch (e: SerializationException) {
        throw NoTemplates(e)
    }
    return entries.orEmpty().mapNotNull(::listedTemplate)
        .filterNot { it.example }
        .map { HomepageTemplate(it.id, it.name, identity.homepageTemplateUrl(it.picture), it.coverPhoto, it.site) }
        .ifEmpty { throw NoTemplates() }
}

// Null for one of a later website that this version can't use.
private fun listedTemplate(entry: JsonElement): ListedTemplate? = try {
    ListJson.decodeFromJsonElement<ListedTemplate>(entry)
} catch (e: IllegalArgumentException) {
    Logger.w(throwable = e, tag = "Homepage") { "skipping a template that doesn't fit" }
    null
}

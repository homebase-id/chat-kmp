package id.homebase.core.ui.screens.homepage

import id.homebase.api.common.OdinId
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** A page the website offers to start from. [site] goes on as it came: only the website knows what is in it. */
data class HomepageTemplate(val id: String, val name: String, val pictureUrl: String, val site: JsonObject)

/** The website's answer isn't a list of templates. */
class NoTemplates(cause: Throwable? = null) : Exception("the website sent no list of templates", cause)

@Serializable
private class ListedTemplate(val id: String, val name: String, val picture: String, val site: JsonObject, val example: Boolean = false)

private val ListJson = Json { ignoreUnknownKeys = true }

/** Without view=site the site sends its signed-in owner to the console. */
internal fun OdinId.homepageSiteUrl(): String = "https://$domainName/?view=site"

/** The website with the template [id] and the owner's own content; for the owner it opens while the homepage is off too. */
internal fun OdinId.homepagePreviewUrl(id: String): String = "https://$domainName/home-preview?site=${id.encodeURLParameter()}"

internal fun OdinId.homepageTemplateUrl(file: String): String = "https://$domainName/homepage-templates/$file"

/** The templates in [list] to choose from: an example is full of made-up text, and the app can't edit it. */
internal fun homepageTemplates(list: String, identity: OdinId): List<HomepageTemplate> = try {
    ListJson.decodeFromString<List<ListedTemplate>>(list)
} catch (e: SerializationException) {
    throw NoTemplates(e)
}.filterNot { it.example }.map { HomepageTemplate(it.id, it.name, identity.homepageTemplateUrl(it.picture), it.site) }

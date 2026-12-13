package id.homebase.api.youauth

import io.ktor.http.formUrlEncode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlin.uuid.Uuid

/** A circle an app creates and owns when it is installed: the owner app's `ac` entry. */
data class AppCircleDeclaration(
    /** A pre-installed app's well-known id, kept on every install: other identities find the circle by it. */
    val id: Uuid? = null,
    val slug: String,
    val name: String,
    val description: String,
    val emoji: String,
    val drives: List<TargetDriveAccessRequest>,
)

/**
 * An app as `/owner/appreg` installs it: registered with its drives and circles, which it then owns.
 * That page hands out no token; it sends the owner back to the return URL.
 */
data class AppRegistrationParams(
    val appId: String,
    val name: String,
    val appSlug: String,
    val drives: List<TargetDriveAccessRequest>,
    val circles: List<AppCircleDeclaration>,
    val permissions: List<AppPermissionType> = emptyList(),
) {
    fun url(
        host: String,
        returnUrl: String,
        cancelUrl: String = returnUrl.withQueryParam("status", "canceled"),
    ): String = "https://$host/owner/appreg?" + listOfNotNull(
        "appId" to appId,
        "n" to name,
        "as" to appSlug,
        "d" to TargetDriveAccessRequest.encodeList(drives),
        permissions.takeIf { it.isNotEmpty() }?.let { "p" to it.joinToString(",") { p -> p.value.toString() } },
        "cd" to "[]",
        "ac" to encodeCircles(),
        "return" to returnUrl,
        "cancel" to cancelUrl,
    ).formUrlEncode()

    private fun encodeCircles(): String = buildJsonArray {
        circles.forEach { circle ->
            add(buildJsonObject {
                circle.id?.let { put("i", JsonPrimitive(it.toString())) }
                put("s", JsonPrimitive(circle.slug))
                put("n", JsonPrimitive(circle.name))
                put("d", JsonPrimitive(circle.description))
                put("e", JsonPrimitive(circle.emoji))
                put("g", JsonArray(circle.drives.map { it.toJsonObject() }))
            })
        }
    }.toString()
}

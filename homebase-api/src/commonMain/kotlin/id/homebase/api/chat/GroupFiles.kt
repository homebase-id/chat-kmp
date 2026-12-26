package id.homebase.api.chat

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.appDataFailedToDecrypt
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.util.strictString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.uuid.Uuid

/** Never change this: it's how every device, and every member's, finds the admin file. */
suspend fun groupAdminFileUniqueId(conversationId: Uuid): Uuid = ByteArrayUtil.reduceSha256Hash("admin$conversationId")

/** Whoever made the file: the creator of a group, or us. */
fun HomebaseFile.author(me: OdinId): OdinId = fileMetadata.originalAuthor ?: fileMetadata.senderOdinId ?: me

/** The group as its conversation file and admin file have it. When neither names admins, [creator] stands in, as a guess. */
data class GroupFiles(val group: GroupState, val creator: OdinId?, val knowsAdmins: Boolean)

/** Null when the conversation file can't be read. [creator] is who made that file, null when nobody can tell. */
fun groupFiles(conversationFile: HomebaseFile, adminFile: HomebaseFile?, creator: OdinId?): GroupFiles? {
    val content = conversationFile.jsonContent() ?: return null
    val admins = adminFile?.jsonContent()?.people("admins")
        ?: (content["adminData"] as? JsonObject)?.people("admins")
        ?: content.people("admins")
    return GroupFiles(
        group = GroupState(
            name = content.strictString("title").orEmpty(),
            members = content.people("recipients").orEmpty(),
            admins = admins ?: setOfNotNull(creator),
        ),
        creator = creator,
        knowsAdmins = admins != null,
    )
}

private fun HomebaseFile.jsonContent(): JsonObject? {
    val content = fileMetadata.appData.content
    if (content.isNullOrEmpty() || appDataFailedToDecrypt()) return null
    return try {
        OdinSystemSerializer.json.parseToJsonElement(content).jsonObject
    } catch (_: Exception) {
        null
    }
}

/** Null when it names nobody. */
private fun JsonObject.people(key: String): Set<OdinId>? = (this[key] as? JsonArray).orEmpty()
    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString && OdinId.isValid(p.content) }?.let { p -> OdinId(p.content) } }
    .toSet().takeIf { it.isNotEmpty() }

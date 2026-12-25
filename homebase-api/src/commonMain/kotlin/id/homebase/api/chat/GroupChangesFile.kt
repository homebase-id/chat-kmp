package id.homebase.api.chat

import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.uuid.Uuid

const val GROUP_CHANGES_FILE_TYPE = 8891

/** Never change this: it's how every device finds the file. */
suspend fun groupChangesUniqueId(conversationId: Uuid): Uuid =
    ByteArrayUtil.reduceSha256Hash("groupChanges$conversationId")

/**
 * [GroupChanges] as the file has them. The header holds 7000 bytes, so each Homebase ID is written once, in [ids], and a
 * row is `[time, sender, kind, ...]`, naming people by their place there: `[1766650000000,3,2,7]`.
 */
@Serializable
private class GroupChangesContent(val ids: List<String>, val changes: List<JsonArray>)

// Stored: never renumber.
private const val FIRST_ADMINS = 0
private const val RENAMED = 1
private const val ADDED = 2
private const val REMOVED = 3
private const val REMOVED_ADMIN = 4
private const val LEFT = 5
private const val ADMIN_ADDED = 6
private const val ADMIN_REMOVED = 7
private const val HEALED = 8
private const val ADDED_WITH_GROUP = 9

/** With the time and sender of the [HEALED] or [ADDED_WITH_GROUP] row they belong to. */
private const val GROUP_MEMBERS = 10
private const val GROUP_ADMINS = 11

private const val NOBODY = -1

private val trustCodes = mapOf(GroupChange.Added.Trust.NewToUs to 1, GroupChange.Added.Trust.AddedBack to 2)

fun GroupChanges.toFileContent(): String {
    val places = LinkedHashMap<OdinId, Int>()
    fun place(who: OdinId) = JsonPrimitive(places.getOrPut(who) { places.size })
    val rows = mutableListOf<JsonArray>()
    fun row(at: Long, by: JsonElement, kind: Int, rest: List<JsonElement> = emptyList()) {
        rows += JsonArray(listOf(JsonPrimitive(at), by, JsonPrimitive(kind)) + rest)
    }
    fun group(change: GroupChange, kind: Int, group: GroupState, trust: List<JsonElement> = emptyList()) {
        val by = place(change.by)
        row(change.at, by, kind, listOf(JsonPrimitive(group.name)) + trust)
        row(change.at, by, GROUP_MEMBERS, (group.members - group.admins).map(::place))
        row(change.at, by, GROUP_ADMINS, group.admins.map(::place))
    }

    if (firstAdmins.isNotEmpty()) row(0, JsonPrimitive(NOBODY), FIRST_ADMINS, firstAdmins.sortedBy { it.domainName }.map(::place))
    for (change in changes.sortedWith(compareBy({ it.at }, { it.by.domainName }, { it.toString() }))) {
        val at = change.at
        val by = place(change.by)
        when (change) {
            is GroupChange.Renamed -> row(at, by, RENAMED, listOfNotNull(change.name?.let(::JsonPrimitive)))
            is GroupChange.Added -> {
                val trust = listOfNotNull(change.trust?.let { JsonPrimitive(trustCodes.getValue(it)) })
                change.group?.let { group(change, ADDED_WITH_GROUP, it, trust) } ?: row(at, by, ADDED, listOf(place(change.who)) + trust)
            }
            is GroupChange.Removed -> row(at, by, if (change.wasAdmin) REMOVED_ADMIN else REMOVED, listOf(place(change.who)))
            is GroupChange.Left -> row(at, by, LEFT)
            is GroupChange.AdminAdded -> row(at, by, ADMIN_ADDED, listOf(place(change.who)))
            is GroupChange.AdminRemoved -> row(at, by, ADMIN_REMOVED, listOf(place(change.who)))
            is GroupChange.Healed -> group(change, HEALED, change.group)
        }
    }
    return OdinSystemSerializer.serialize(GroupChangesContent(places.keys.map { it.domainName }, rows))
}

/** [me] is whose file it is: a group we were added with is about us. Throws on content that isn't a changes file. */
fun groupChangesOf(content: String, me: OdinId): GroupChanges {
    val file = OdinSystemSerializer.deserialize<GroupChangesContent>(content)
    val ids = file.ids.map(::OdinId)
    fun JsonArray.at() = this[0].jsonPrimitive.long
    fun JsonArray.by() = this[1].jsonPrimitive.int
    fun JsonArray.kind() = this[2].jsonPrimitive.int
    fun JsonArray.people() = drop(3).map { ids[it.jsonPrimitive.int] }
    fun JsonArray.trust() = getOrNull(4)?.jsonPrimitive?.int?.let { code -> trustCodes.entries.firstOrNull { it.value == code }?.key }
    fun JsonArray.person() = ids[this[3].jsonPrimitive.int]
    fun JsonArray.text() = getOrNull(3)?.jsonPrimitive?.contentOrNull

    val groupRows = file.changes.filter { it.kind() == GROUP_MEMBERS || it.kind() == GROUP_ADMINS }
        .groupBy { Triple(it.at(), it.by(), it.kind()) }
    fun JsonArray.group(): GroupState {
        fun people(kind: Int) = groupRows[Triple(at(), by(), kind)].orEmpty().flatMap { it.people() }.toSet()
        val admins = people(GROUP_ADMINS)
        return GroupState(text().orEmpty(), members = people(GROUP_MEMBERS) + admins, admins = admins)
    }

    val firstAdmins = file.changes.filter { it.kind() == FIRST_ADMINS }.flatMap { it.people() }
    val changes = file.changes.filter { it.by() != NOBODY }.mapNotNull { row ->
        val at = row.at()
        val by = ids[row.by()]
        when (row.kind()) {
            RENAMED -> GroupChange.Renamed(at, by, row.text())
            ADDED -> GroupChange.Added(at, by, row.person(), trust = row.trust())
            REMOVED -> GroupChange.Removed(at, by, row.person())
            REMOVED_ADMIN -> GroupChange.Removed(at, by, row.person(), wasAdmin = true)
            LEFT -> GroupChange.Left(at, by)
            ADMIN_ADDED -> GroupChange.AdminAdded(at, by, row.person())
            ADMIN_REMOVED -> GroupChange.AdminRemoved(at, by, row.person())
            HEALED -> GroupChange.Healed(at, by, row.group())
            ADDED_WITH_GROUP -> GroupChange.Added(at, by, me, row.group(), row.trust())
            else -> null
        }
    }
    return GroupChanges(changes.toSet(), firstAdmins.toSet())
}

package id.homebase.api.chat

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.appDataFailedToDecrypt
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/** What changed in a group on top of its conversation file and admin file; our own devices only, never sent. */
const val GROUP_CHANGES_FILE_TYPE = 8891

/** Never change this: it's how every device finds the file. */
suspend fun groupChangesUniqueId(conversationId: Uuid): Uuid =
    ByteArrayUtil.reduceSha256Hash("groupChanges$conversationId")

/**
 * [GroupChanges] as the file has them. The header holds 7000 bytes, so each Homebase ID is written once, in [ids]: first
 * the admins of [whole], then its other members, then anyone else. A row of [people] is `[place in ids, what, time]`.
 */
@Serializable
private class GroupChangesContent(val ids: List<OdinId>, val people: List<List<Long>>, val name: Name? = null, val whole: Whole? = null) {
    @Serializable
    class Name(val at: Long, val name: String? = null)

    @Serializable
    class Whole(val at: Long, val name: String, val admins: Int, val members: Int)
}

// Stored: never renumber.
private const val IN = 1L

/** Also no admin since then, unless a later row says so. */
private const val OUT = 2L
private const val ADMIN = 3L
private const val NO_ADMIN = 4L
private const val ADMIN_UNTIL = 5L

fun GroupChanges.toFileContent(): String {
    val admins = whole?.value?.run { admins.intersect(members) }.orEmpty()
    val members = whole?.value?.members.orEmpty()
    val ids = (admins + members + people.keys).toList()
    val places = ids.withIndex().associate { (place, who) -> who to place.toLong() }
    val rows = people.entries.sortedBy { it.key.domainName }.flatMap { (who, line) ->
        fun row(what: Long, at: Long) = listOf(places.getValue(who), what, at)
        val out = line.member?.takeIf { !it.value }
        listOfNotNull(
            line.member?.let { row(if (it.value) IN else OUT, it.at) },
            line.admin?.takeUnless { !it.value && it.at == out?.at }?.let { row(if (it.value) ADMIN else NO_ADMIN, it.at) },
            line.adminUntil?.let { row(ADMIN_UNTIL, it) },
        )
    }
    return OdinSystemSerializer.serialize(
        GroupChangesContent(
            ids = ids,
            people = rows,
            name = name?.let { GroupChangesContent.Name(it.at, it.value) },
            whole = whole?.let { GroupChangesContent.Whole(it.at, it.value.name, admins.size, members.size) },
        ),
    )
}

/** Throws on content that isn't a changes file. */
fun groupChangesOf(content: String): GroupChanges {
    val file = OdinSystemSerializer.deserialize<GroupChangesContent>(content)
    val people = file.people.groupBy({ file.ids[it[0].toInt()] }, { it[1] to it[2] }).mapValues { (_, rows) ->
        fun at(what: Long) = rows.firstOrNull { it.first == what }?.second
        PersonLine(
            member = at(IN)?.let { Since(it, true) } ?: at(OUT)?.let { Since(it, false) },
            admin = at(ADMIN)?.let { Since(it, true) } ?: (at(NO_ADMIN) ?: at(OUT))?.let { Since(it, false) },
            adminUntil = at(ADMIN_UNTIL),
        )
    }
    return GroupChanges(
        whole = file.whole?.let { Since(it.at, GroupState(it.name, file.ids.take(it.members).toSet(), file.ids.take(it.admins).toSet())) },
        name = file.name?.let { Since(it.at, it.name) },
        people = people,
    )
}

/** Only our own file counts: others can put one with the same id on our drive. */
fun HomebaseFile.isOurs(me: OdinId): Boolean = listOfNotNull(fileMetadata.originalAuthor, fileMetadata.senderOdinId).all { it == me }

/** Null for one that isn't [me]'s own, is deleted or can't be read. */
fun groupChangesIn(file: HomebaseFile, me: OdinId): GroupChanges? {
    val content = file.fileMetadata.appData.content
    if (!file.isOurs(me) || content.isNullOrEmpty() || file.isSoftDeleted() || file.appDataFailedToDecrypt()) return null
    return try {
        groupChangesOf(content)
    } catch (e: Exception) {
        Logger.w(tag = "GroupChanges", throwable = e) { "unreadable group changes file ${file.fileId}" }
        null
    }
}

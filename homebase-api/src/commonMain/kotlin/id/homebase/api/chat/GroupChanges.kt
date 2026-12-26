package id.homebase.api.chat

import id.homebase.api.HomebaseProtocol
import id.homebase.api.common.OdinId

/** What a chat group is called, who is in it and who runs it. */
data class GroupState(val name: String, val members: Set<OdinId>, val admins: Set<OdinId>)

/** One change to a group: who made it ([by], as our own server saw it) and when they sent it. */
sealed interface GroupChange {
    val at: Long
    val by: OdinId

    /** A null [name] is the one in the group's file: today's app doesn't say it. */
    data class Renamed(override val at: Long, override val by: OdinId, val name: String?) : GroupChange

    /** [group] only when it's us who were added: we take the whole group from it. */
    data class Added(override val at: Long, override val by: OdinId, val who: OdinId, val group: GroupState? = null) : GroupChange
    data class Removed(override val at: Long, override val by: OdinId, val who: OdinId, val wasAdmin: Boolean = false) : GroupChange
    data class Left(override val at: Long, override val by: OdinId) : GroupChange
    data class AdminAdded(override val at: Long, override val by: OdinId, val who: OdinId) : GroupChange
    data class AdminRemoved(override val at: Long, override val by: OdinId, val who: OdinId) : GroupChange
    data class Healed(override val at: Long, override val by: OdinId, val group: GroupState) : GroupChange
}

/** A value and when it was set. */
data class Since<out T>(val at: Long, val value: T)

/**
 * What changed about one person; null is as the group's files say. What they sent before [adminUntil] counts as an admin's;
 * of someone who is one now, everything does.
 */
data class PersonLine(val member: Since<Boolean>? = null, val admin: Since<Boolean>? = null, val adminUntil: Long? = null) {
    val newestAt: Long get() = maxOf(member?.at ?: 0, admin?.at ?: 0, adminUntil ?: 0)
}

/**
 * What changed in one group since its files, as it is now: the latest change wins, line by line, so it doesn't matter in
 * which order they come or how often. [whole] is the group someone told us in full; it stands in for the files, and nothing
 * older than it counts. A null [name] is the one in the files.
 */
data class GroupChanges(
    val whole: Since<GroupState>? = null,
    val name: Since<String?>? = null,
    val people: Map<OdinId, PersonLine> = emptyMap(),
) {
    val isEmpty: Boolean get() = this == GroupChanges()

    val newestAt: Long get() = maxOf(whole?.at ?: 0, name?.at ?: 0, people.values.maxOfOrNull { it.newestAt } ?: 0)

    fun knowsAdmins(files: GroupFiles?): Boolean =
        files?.knowsAdmins == true || whole != null || people.values.any { it.admin?.value == true }

    /** The group: [files], null when we don't have them, with this on top. */
    fun on(files: GroupFiles?): GroupState {
        val base = base(files)
        val members = (base.members + people.keys).filterTo(LinkedHashSet()) { people[it]?.member?.value ?: (it in base.members) }
        val admins = members.filterTo(LinkedHashSet()) { people[it]?.admin?.value ?: (it in base.admins) }
        return GroupState(
            name = if (name != null) name.value ?: files?.group?.name.orEmpty() else base.name,
            members = members,
            // Nobody left to run it: every app picks the same one. Not when that's only because we don't know who does.
            admins = if (knowsAdmins(files)) admins.ifEmpty { setOfNotNull(members.minByOrNull { it.domainName }) } else admins,
        )
    }

    /** Two of our own devices' lines put together. */
    operator fun plus(other: GroupChanges): GroupChanges {
        val whole = later(whole, other.whole) { a, b -> if (a.toString() <= b.toString()) a else b }
        val after = whole?.at ?: Long.MIN_VALUE
        val name = later(name, other.name) { a, b -> listOfNotNull(a, b).minOrNull() }
        val people = (people.keys + other.people.keys).associateWith { people[it].plus(other.people[it]).since(after) }
        return GroupChanges(whole, name?.takeIf { it.at > after }, people.filterValues { it != PersonLine() })
    }

    /** With [change], unless its sender had no right to it: then null. */
    fun with(change: GroupChange, files: GroupFiles?, me: OdinId): GroupChanges? {
        if (whole != null && change.at <= whole.at) return this
        val now = on(files)
        if (!mayMake(change, now, files, me)) return null
        fun line(who: OdinId, line: PersonLine) = GroupChanges(people = mapOf(who to line))
        fun out(who: OdinId, wasAdmin: Boolean) = line(
            who, PersonLine(Since(change.at, false), Since(change.at, false), change.at.takeIf { wasAdmin || who in now.admins }),
        )
        return this + when (change) {
            is GroupChange.Renamed ->
                if (change.name == null && change.by != files?.creator) return this
                else GroupChanges(name = Since(change.at, change.name))
            is GroupChange.Added -> change.group?.let { GroupChanges(whole = Since(change.at, it)) }
                ?: line(change.who, PersonLine(member = Since(change.at, true)))
            is GroupChange.Removed -> out(change.who, change.wasAdmin)
            is GroupChange.Left -> out(change.by, wasAdmin = false)
            is GroupChange.AdminAdded -> line(change.who, PersonLine(admin = Since(change.at, true)))
            is GroupChange.AdminRemoved -> line(change.who, PersonLine(admin = Since(change.at, false), adminUntil = change.at))
            is GroupChange.Healed -> GroupChanges(whole = Since(change.at, change.group))
        }
    }

    private fun mayMake(change: GroupChange, now: GroupState, files: GroupFiles?, me: OdinId): Boolean = when {
        change is GroupChange.Left -> true
        change.by in now.admins || change.at < adminUntil(change.by, files) -> true
        change is GroupChange.Added && change.who == me ->
            files == null && whole == null || change.by in now.members && (me !in now.members || !knowsAdmins(files))
        else -> false
    }

    /** When [who] stopped being an admin, 0 when we don't know that they were one. */
    private fun adminUntil(who: OdinId, files: GroupFiles?): Long {
        val line = people[who] ?: return 0
        return line.adminUntil ?: line.admin?.takeIf { !it.value && who in base(files).admins }?.at ?: 0
    }

    /**
     * With [changes], in the order they were sent. One refused because its sender isn't an admin may count after all once we
     * learn they are, or were; so may one that added us, once we learn we were out. Then [heard], all the changes ever sent to
     * this group, is asked for theirs.
     */
    suspend fun withAll(changes: Collection<GroupChange>, files: GroupFiles?, me: OdinId, heard: suspend () -> List<GroupChange>): GroupChanges {
        var state = this
        var next = changes.sortedWith(inOrderSent)
        while (next.isNotEmpty()) {
            val again = mutableSetOf<OdinId>()
            var iWent = false
            for (change in next) {
                val before = state
                state = state.with(change, files, me) ?: continue
                if (state == before) continue
                val was = before.on(files)
                val now = state.on(files)
                again += now.admins - was.admins
                again += state.people.keys.filter { it !in was.admins && state.adminUntil(it, files) > before.adminUntil(it, files) }
                iWent = iWent || me in was.members && me !in now.members
            }
            next = if (again.isEmpty() && !iWent) emptyList() else (changes + heard()).distinct()
                .filter { it.by in again || iWent && it is GroupChange.Added && it.who == me }.sortedWith(inOrderSent)
        }
        return state
    }

    /** As much of this as fits one file: who is as the files say goes first, then whose line is oldest. */
    fun fitted(files: GroupFiles?, fits: (GroupChanges) -> Boolean = { HomebaseProtocol.fitsHeaderContent(it.toFileContent()) }): GroupChanges {
        var kept = this
        while (!fits(kept) && kept.people.isNotEmpty()) {
            val base = kept.base(files)
            val oldestFirst = kept.people.entries.sortedWith(compareBy({ it.value.newestAt }, { it.key.domainName }))
            val drop = oldestFirst.firstOrNull { (who, line) ->
                (line.member?.value ?: (who in base.members)) == (who in base.members) &&
                    (line.admin?.value ?: (who in base.admins)) == (who in base.admins)
            } ?: oldestFirst.first()
            kept = kept.copy(people = kept.people - drop.key)
        }
        return kept
    }

    private fun base(files: GroupFiles?) = whole?.value ?: files?.group ?: GroupState("", emptySet(), emptySet())
}

private val inOrderSent = compareBy<GroupChange>({ it.at }, { it.by.domainName }, { it.toString() })

private inline fun <T> later(a: Since<T>?, b: Since<T>?, atOnce: (T, T) -> T): Since<T>? = when {
    a == null || b == null -> a ?: b
    a.at == b.at -> Since(a.at, atOnce(a.value, b.value))
    else -> if (a.at > b.at) a else b
}

private fun PersonLine?.plus(other: PersonLine?): PersonLine {
    if (this == null || other == null) return this ?: other ?: PersonLine()
    val admin = later(admin, other.admin) { a, b -> a && b }
    val known = listOfNotNull(adminUntil, other.adminUntil).maxOrNull()
    // One says they were made an admin, the other that they no longer are: they were until then, or until they first lost it.
    val made = (this.admin?.takeIf { it.value } ?: other.admin?.takeIf { it.value })?.at
    val until = admin?.at?.takeIf { !admin.value && made != null && made > (known ?: 0) } ?: known
    return PersonLine(
        member = later(member, other.member) { a, b -> a && b },
        admin = admin,
        adminUntil = until.takeIf { admin?.value != true },
    )
}

private fun PersonLine.since(after: Long) =
    PersonLine(member?.takeIf { it.at > after }, admin?.takeIf { it.at > after }, adminUntil?.takeIf { it > after })

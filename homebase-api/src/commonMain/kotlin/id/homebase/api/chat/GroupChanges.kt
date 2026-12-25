package id.homebase.api.chat

import id.homebase.api.HomebaseProtocol
import id.homebase.api.common.OdinId

/** What a chat group is called, who is in it and who runs it. */
data class GroupState(val name: String, val members: Set<OdinId>, val admins: Set<OdinId>)

/** The group as its conversation file and admin file have it; [knowsAdmins] is false when [admins] is only a guess. */
data class GroupBase(val state: GroupState, val creator: OdinId?, val knowsAdmins: Boolean)

/** One change to a group: who made it ([by], as our own server saw it) and when they sent it. */
sealed interface GroupChange {
    val at: Long
    val by: OdinId

    /** A null [name] is the one in the group's file: today's app doesn't say it. */
    data class Renamed(override val at: Long, override val by: OdinId, val name: String?) : GroupChange

    /**
     * [group] only when it's us who were added: we take the whole group from it. [trust] is why we took it from someone we
     * didn't know as an admin, by the copy we had then; the copy moves on, so it's kept.
     */
    data class Added(
        override val at: Long,
        override val by: OdinId,
        val who: OdinId,
        val group: GroupState? = null,
        val trust: Trust? = null,
    ) : GroupChange {
        enum class Trust {
            /** We didn't have the group, or no admin of it. */
            NewToUs,

            /** We had left or been removed, and they were in the copy we still had. */
            AddedBack,
        }
    }
    data class Removed(override val at: Long, override val by: OdinId, val who: OdinId, val wasAdmin: Boolean = false) : GroupChange
    data class Left(override val at: Long, override val by: OdinId) : GroupChange
    data class AdminAdded(override val at: Long, override val by: OdinId, val who: OdinId) : GroupChange
    data class AdminRemoved(override val at: Long, override val by: OdinId, val who: OdinId) : GroupChange
    data class Healed(override val at: Long, override val by: OdinId, val group: GroupState) : GroupChange
}

/** [state] is the files' group with the changes in [counted] on top. */
data class GroupView(val state: GroupState, val counted: Set<GroupChange>) {
    val newestAt: Long? get() = counted.maxOfOrNull { it.at }
}

/**
 * The changes to one group on top of its files. All of them are kept, also those overtaken since and those whose sender
 * isn't known as an admin: the group is worked out by going through them in the order they were sent, so any two apps
 * holding the same changes agree, whatever order they came in.
 *
 * [firstAdmins] are the admins known when the first change was recorded: the files move on, and judging an old change by
 * a newer admin list would undo it.
 */
data class GroupChanges(
    val changes: Set<GroupChange> = emptySet(),
    val firstAdmins: Set<OdinId> = emptySet(),
) {
    val isEmpty: Boolean get() = changes.isEmpty()

    operator fun plus(other: GroupChanges): GroupChanges {
        val all = changes + other.changes
        val trusted = all.mapNotNull { (it as? GroupChange.Added)?.takeIf { added -> added.trust != null }?.copy(trust = null) }
        return GroupChanges(all - trusted.toSet(), firstAdmins + other.firstAdmins)
    }

    internal fun adminsAtFirst(base: GroupBase?): Set<OdinId> =
        firstAdmins.ifEmpty { base?.state?.run { admins.intersect(members) }.orEmpty() }

    /** With [new] recorded by the copy of the group we have now, [base]. */
    fun recorded(new: Set<GroupChange>, base: GroupBase?, me: OdinId): GroupChanges {
        val first = firstAdmins.ifEmpty { base?.takeIf { it.knowsAdmins }?.state?.run { admins.intersect(members) }.orEmpty() }
        val all = copy(firstAdmins = first) + GroupChanges(new)
        return all + GroupChanges(all.worked(base, me, trusting = true).newlyTrusted.toSet())
    }

    /** The group [me] sees; [base] is null when we don't have its file. */
    fun on(base: GroupBase?, me: OdinId): GroupView = worked(base, me, trusting = false).view()

    private fun worked(base: GroupBase?, me: OdinId, trusting: Boolean): GroupReplay {
        val sorted = changes.sortedWith(inOrderSent)
        fun replay(wereAdmins: Set<OdinId>, werent: Set<OdinId>, meIn: Boolean) =
            GroupReplay(this, base, me, wereAdmins, werent, meIn, trusting).also { replay -> sorted.forEach(replay::take) }

        // The files may already be without us; an "added" from before we went isn't us being added back.
        fun replay(wereAdmins: Set<OdinId>, werent: Set<OdinId>) =
            replay(wereAdmins, werent, meIn = true).takeIf { it.iWentFirst() } ?: replay(wereAdmins, werent, meIn = false)

        // The files can be ahead of the changes, so who was an admin before the first one we hold about them is read off
        // the changes: whoever an admin took it from was, and whoever an admin gave it to wasn't. Each has to hold with the
        // other people's: what someone sent while they weren't an admin can't be what decides it.
        val given = sorted.mapNotNull { it as? GroupChange.AdminAdded }.filter { it.who != it.by }.groupBy({ it.who }, { it.by })
        var werent = given.keys.intersect(adminsAtFirst(base))
        var were = emptySet<OdinId>()
        var unfounded = emptySet<OdinId>()

        // One at a time, and first whoever nobody else in question made an admin: settling them can settle the others.
        fun Set<OdinId>.firstToSettle(inQuestion: Set<OdinId>) =
            firstOrNull { who -> given[who].orEmpty().none { it in inQuestion } } ?: first()

        while (true) {
            val replay = replay(were, werent)
            val taken = replay.firstAdminChanges(pastHeals = false).filterValues { it.tookAdmin(base?.creator) }.keys
            val undone = were - replay.lostAdmin(base?.creator)
            val more = taken - were - unfounded
            val first = replay.firstAdminChanges(pastHeals = true)
            val notGiven = given.keys.filter { it in werent && first[it] !is GroupChange.AdminAdded }.toSet()
            when {
                undone.isNotEmpty() -> {
                    were = were - undone
                    unfounded = unfounded + undone
                }
                more.isNotEmpty() -> were = were + more.firstToSettle(inQuestion = more)
                notGiven.isNotEmpty() -> {
                    werent = werent - notGiven.firstToSettle(inQuestion = werent)
                    were = emptySet()
                    unfounded = emptySet()
                }
                else -> return replay
            }
        }
    }

    /** As much of this as fits one file: what no longer matters goes first, then the oldest. */
    fun fitted(base: GroupBase?, me: OdinId, fits: (GroupChanges) -> Boolean = ::fitsOneFile): GroupChanges {
        var kept = this
        while (!fits(kept) && !kept.isEmpty) {
            val drop = kept.noLongerMatters(kept.on(base, me), base, me).firstOrNull() ?: kept.changes.minWith(inOrderSent)
            kept = kept.copy(changes = kept.changes - drop)
        }
        return kept
    }

    /** The overtaken, oldest first, then those whose sender had no right to them. */
    internal fun noLongerMatters(view: GroupView, base: GroupBase?, me: OdinId): Sequence<GroupChange> {
        val (counted, others) = changes.sortedWith(inOrderSent).partition { it in view.counted }
        return counted.asSequence().filter { it.isOvertaken(view) && canLose(it, view, base, me) } +
            others.asSequence().filter { canLose(it, view, base, me) }
    }

    private fun GroupChange.isOvertaken(view: GroupView): Boolean {
        val newer = view.counted.filter { inOrderSent.compare(it, this) > 0 }
        return sets().all { item -> newer.any { item in it.sets() || Item.Everything in it.sets() } }
    }

    /**
     * An overtaken change can still be what makes another count, so the group is worked out again without it, also as it
     * will be once the creator's app has written what it knows into the files.
     */
    private fun canLose(change: GroupChange, view: GroupView, base: GroupBase?, me: OdinId): Boolean {
        val fewer = copy(changes = changes - change)
        fun same(base: GroupBase?): Boolean {
            val with = on(base, me)
            val without = fewer.on(base, me)
            return without.state == with.state && without.counted == with.counted - change
        }
        return same(base) && (base == null || same(base.copy(state = view.state)))
    }
}

private fun fitsOneFile(changes: GroupChanges) = HomebaseProtocol.fitsHeaderContent(changes.toFileContent())

/** At the same time the first sender by Homebase ID wins, so theirs goes last. */
private val inOrderSent: Comparator<GroupChange> = compareBy<GroupChange> { it.at }
    .thenByDescending { it.by.domainName }
    .thenBy { it.toString() }

private sealed interface Item {
    data object Name : Item
    data object Everything : Item
    data class Member(val who: OdinId) : Item
    data class Admin(val who: OdinId) : Item
}

private fun GroupChange.sets(): Set<Item> = when (this) {
    is GroupChange.Renamed -> setOf(Item.Name)
    is GroupChange.Added -> setOf(if (group != null) Item.Everything else Item.Member(who))
    is GroupChange.Removed -> setOf(Item.Member(who), Item.Admin(who))
    is GroupChange.Left -> setOf(Item.Member(by), Item.Admin(by))
    is GroupChange.AdminAdded -> setOf(Item.Admin(who))
    is GroupChange.AdminRemoved -> setOf(Item.Admin(who))
    is GroupChange.Healed -> setOf(Item.Everything)
}

private fun GroupChange.about(): OdinId = when (this) {
    is GroupChange.Added -> who
    is GroupChange.Removed -> who
    is GroupChange.AdminAdded -> who
    is GroupChange.AdminRemoved -> who
    is GroupChange.Left, is GroupChange.Renamed, is GroupChange.Healed -> by
}

// Leaving doesn't say it: nobody's own word gives them a right. The group's file names its creator.
private fun GroupChange.tookAdmin(creator: OdinId?): Boolean = when (this) {
    is GroupChange.AdminRemoved -> true
    is GroupChange.Removed -> wasAdmin
    is GroupChange.Left -> by == creator
    else -> false
}

private class GroupReplay(
    held: GroupChanges,
    private val base: GroupBase?,
    private val me: OdinId,
    wereAdmins: Set<OdinId>,
    werent: Set<OdinId>,
    meIn: Boolean,
    private val trusting: Boolean,
) {
    /** The group as shown, and as its senders are judged by: the files may already be ahead of the changes. */
    private class Sets(members: Set<OdinId>, admins: Set<OdinId>) {
        val members = members.toMutableSet()
        val admins = admins.toMutableSet()

        fun isAdmin(who: OdinId) = who in admins && who in members
        fun hasAdmin() = admins.any { it in members }

        fun add(who: OdinId) {
            if (members.add(who)) admins -= who
        }

        fun remove(who: OdinId) {
            members -= who
            admins -= who
        }

        fun makeAdmin(who: OdinId) {
            if (who in members) admins += who
        }

        fun become(group: GroupState) {
            members.clear()
            members += group.members
            admins.clear()
            admins += group.admins
        }
    }

    private val shown = Sets(base?.state?.members.orEmpty(), base?.state?.admins.orEmpty())
    private val judged = Sets(
        members = base?.state?.members.orEmpty() + held.firstAdmins + wereAdmins + if (meIn) setOf(me) else emptySet(),
        admins = held.adminsAtFirst(base) + wereAdmins - werent,
    )
    private var name: String? = null
    private var haveGroup = base != null
    private var knowsAdmins = base?.knowsAdmins == true || held.firstAdmins.isNotEmpty()
    private val counted = LinkedHashSet<GroupChange>()
    private val joined = mutableSetOf<OdinId>()
    private val gone = mutableSetOf<OdinId>()
    private val leavers = held.changes.mapNotNull { (it as? GroupChange.Left)?.by ?: (it as? GroupChange.Removed)?.who }.toSet()
    val newlyTrusted = LinkedHashSet<GroupChange.Added>()

    fun take(change: GroupChange) {
        if (!mayMake(change)) return
        counted += change
        // An admin made them one and they went since: a member, even if the files are already without them.
        if (change is GroupChange.AdminAdded && change.who in leavers && change.who !in gone) judged.members += change.who
        val hadAdmin = judged.hasAdmin()
        when (change) {
            is GroupChange.Renamed -> name = change.name
            is GroupChange.Added -> change.group?.let(::become) ?: both { add(change.who) }
            is GroupChange.Removed -> both { remove(change.who) }
            is GroupChange.Left -> both { remove(change.by) }
            is GroupChange.AdminAdded -> both { makeAdmin(change.who) }
            is GroupChange.AdminRemoved -> both { admins -= change.who }
            is GroupChange.Healed -> become(change.group)
        }
        when (change) {
            is GroupChange.Left -> goes(change.by)
            is GroupChange.Removed -> goes(change.who)
            is GroupChange.Added -> join(change.group?.members ?: setOf(change.who))
            is GroupChange.Healed -> join(change.group.members)
            is GroupChange.AdminAdded -> knowsAdmins = true
            else -> Unit
        }
        haveGroup = true
        if (hadAdmin && !judged.hasAdmin()) {
            judged.members.minByOrNull { it.domainName }?.let { first ->
                both {
                    members += first
                    admins += first
                }
            }
        }
    }

    private fun goes(who: OdinId) {
        gone += who
        joined -= who
    }

    private fun join(who: Set<OdinId>) {
        joined += who
        gone -= who
    }

    private fun mayMake(change: GroupChange): Boolean {
        val byAdmin = judged.isAdmin(change.by)
        return when (change) {
            is GroupChange.Left -> true
            is GroupChange.Renamed -> byAdmin && (change.name != null || change.by == base?.creator)
            is GroupChange.Healed -> byAdmin && change.group.hasAdmin()
            is GroupChange.Added -> byAdmin || change.who == me && isTrusted(change)
            is GroupChange.Removed, is GroupChange.AdminAdded, is GroupChange.AdminRemoved -> byAdmin
        }
    }

    private fun isTrusted(added: GroupChange.Added): Boolean {
        if (added.by in gone || me in joined) return false
        val trust = if (me in gone) GroupChange.Added.Trust.AddedBack else GroupChange.Added.Trust.NewToUs
        if (added.trust == trust) return true
        val now = trusting && when (trust) {
            GroupChange.Added.Trust.AddedBack -> added.by in judged.members
            GroupChange.Added.Trust.NewToUs -> !haveGroup || added.by in judged.members && (me !in judged.members || !knowsAdmins)
        }
        if (now) newlyTrusted += added.copy(trust = trust)
        return now
    }

    private fun become(group: GroupState) {
        both { become(group) }
        name = group.name
        if (group.hasAdmin()) knowsAdmins = true
    }

    private inline fun both(change: Sets.() -> Unit) {
        shown.change()
        judged.change()
    }

    /** Whom a counted change says were admins until it. */
    fun lostAdmin(creator: OdinId?): Set<OdinId> = counted.filter { it.tookAdmin(creator) }.map { it.about() }.toSet()

    /** Per person, the first counted change that touches whether they're an admin. */
    fun firstAdminChanges(pastHeals: Boolean): Map<OdinId, GroupChange> {
        val first = LinkedHashMap<OdinId, GroupChange>()
        for (change in counted) {
            when (change) {
                is GroupChange.Renamed -> continue
                is GroupChange.Added -> if (change.group == null || pastHeals) continue else break
                is GroupChange.Healed -> if (pastHeals) continue else break
                else -> Unit
            }
            val who = change.about()
            if (who !in first) first[who] = change
        }
        return first
    }

    fun iWentFirst(): Boolean {
        val first = counted.firstOrNull {
            it is GroupChange.Left && it.by == me || it is GroupChange.Removed && it.who == me || it is GroupChange.Added && it.who == me
        }
        return first != null && first !is GroupChange.Added
    }

    fun view() = GroupView(
        state = GroupState(
            name = name ?: base?.state?.name.orEmpty(),
            members = shown.members,
            admins = shown.admins.intersect(shown.members),
        ),
        counted = counted,
    )
}

private fun GroupState.hasAdmin() = admins.any { it in members }

package id.homebase.api.chat

import id.homebase.api.HomebaseProtocol
import id.homebase.api.common.OdinId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val HISTORIES = 500

class GroupChangesTest {

    private val ann = OdinId("ann.example")
    private val bo = OdinId("bo.example")
    private val cy = OdinId("cy.example")
    private val dee = OdinId("dee.example")
    private val eve = OdinId("eve.example")
    private val me = OdinId("me.example")
    private val everyone = setOf(ann, bo, cy, dee, me)

    private fun base(
        members: Set<OdinId> = everyone,
        admins: Set<OdinId> = setOf(ann, bo),
        name: String = "File's name",
        creator: OdinId = ann,
        knowsAdmins: Boolean = true,
    ) = GroupBase(GroupState(name, members, admins), creator, knowsAdmins)

    private fun view(vararg changes: GroupChange, base: GroupBase? = base()) = GroupChanges().recorded(changes.toSet(), base, me).on(base, me)

    private fun assertNothingChanged(vararg changes: GroupChange, base: GroupBase = base()) =
        assertEquals(base.state, view(*changes, base = base).state)

    // region rules

    @Test
    fun theLatestNameWins() {
        val later = GroupChange.Renamed(20, bo, "Later")
        val earlier = GroupChange.Renamed(10, ann, "Earlier")

        assertEquals("Later", view(later, earlier).state.name)
    }

    @Test
    fun atTheSameTimeTheFirstSenderByHomebaseIdWins() =
        assertEquals("Ann's", view(GroupChange.Renamed(10, ann, "Ann's"), GroupChange.Renamed(10, bo, "Bo's")).state.name)

    @Test
    fun aRenameWithoutANameByTheCreatorMeansTheFilesName() {
        val bos = GroupChange.Renamed(10, bo, "Bo's")

        assertEquals("File's name", view(bos, GroupChange.Renamed(20, ann, null)).state.name)
        assertEquals("Bo's", view(bos, GroupChange.Renamed(20, bo, null)).state.name)
    }

    @Test
    fun aChangeByAnAdminCounts() {
        assertEquals(everyone + eve, view(GroupChange.Added(10, bo, eve)).state.members)
        assertEquals(everyone - cy, view(GroupChange.Removed(10, bo, cy)).state.members)
        assertEquals(setOf(ann, bo, cy), view(GroupChange.AdminAdded(10, bo, cy)).state.admins)
        assertEquals(setOf(bo), view(GroupChange.AdminRemoved(10, bo, ann)).state.admins)
        assertEquals("New", view(GroupChange.Renamed(10, bo, "New")).state.name)
        val healed = GroupState("Healed", setOf(bo, cy, me), setOf(bo))
        assertEquals(healed, view(GroupChange.Healed(10, bo, healed)).state)
    }

    @Test
    fun theSameChangeByAMemberWhoIsntAnAdminChangesNothing() {
        assertNothingChanged(GroupChange.Added(10, cy, eve))
        assertNothingChanged(GroupChange.Removed(10, cy, dee))
        assertNothingChanged(GroupChange.AdminAdded(10, cy, cy))
        assertNothingChanged(GroupChange.AdminRemoved(10, cy, ann))
        assertNothingChanged(GroupChange.Renamed(10, cy, "New"))
        assertNothingChanged(GroupChange.Healed(10, cy, GroupState("Healed", setOf(cy, me), setOf(cy))))
    }

    @Test
    fun anyMemberCanLeave() = assertEquals(everyone - cy, view(GroupChange.Left(10, cy)).state.members)

    @Test
    fun whoLeavesOrIsRemovedStopsBeingAnAdmin() {
        for (gone in listOf(GroupChange.Left(10, bo), GroupChange.Removed(10, ann, bo))) {
            assertEquals(setOf(ann), view(gone).state.admins)
            val back = view(gone, GroupChange.Added(20, ann, bo)).state
            assertTrue(bo in back.members)
            assertEquals(setOf(ann), back.admins, "added back as a member, not as an admin")
        }
    }

    @Test
    fun someoneWhoIsntAMemberCantBeAnAdmin() {
        assertNothingChanged(GroupChange.AdminAdded(10, ann, eve))
        assertNothingChanged(
            GroupChange.Renamed(10, eve, "Eve's"),
            base = base(admins = setOf(ann, bo, eve)).let { it.copy(state = it.state.copy(admins = setOf(ann, bo))) },
        )
        val listsAnOutsider = base(admins = setOf(ann, eve))
        assertEquals("File's name", view(GroupChange.Renamed(10, eve, "Eve's"), base = listsAnOutsider).state.name)
    }

    @Test
    fun aChangeFromBeforeItsSenderWasAnAdminDoesntCountEvenOnceTheFilesListThem() {
        val early = GroupChange.Renamed(5, cy, "Cy's")
        val promoted = GroupChange.AdminAdded(10, ann, cy)

        assertEquals("File's name", view(early, promoted).state.name)
        assertEquals("File's name", view(early, promoted, base = base(admins = setOf(ann, bo, cy))).state.name)
        assertEquals("Cy's", view(early.copy(at = 15), promoted).state.name)
    }

    @Test
    fun aChangeWaitsUntilItsSenderIsKnownAsAnAdmin() {
        val byCy = GroupChange.Removed(20, cy, dee)

        assertNothingChanged(byCy)
        assertEquals(everyone - dee, view(byCy, GroupChange.AdminAdded(10, ann, cy)).state.members)
    }

    @Test
    fun whatAnAdminDidStaysDoneWhenTheyStopBeingOne() {
        val byBo = GroupChange.Removed(10, bo, cy)

        for (end in listOf(GroupChange.AdminRemoved(20, ann, bo), GroupChange.Left(20, bo), GroupChange.Removed(20, ann, bo))) {
            assertFalse(cy in view(byBo, end).state.members)
        }
    }

    /** An app that was offline gets the creator's newer admin file, without Bo, together with the messages. */
    @Test
    fun anAdminTheFilesNoLongerNameIsStillJudgedAsOne() {
        val byBo = GroupChange.Removed(10, bo, cy)
        val withoutBo = base(admins = setOf(ann))

        assertFalse(cy in view(byBo, GroupChange.AdminRemoved(20, ann, bo), base = withoutBo).state.members)
        val gone = base(members = everyone - bo, admins = setOf(ann))
        assertFalse(cy in view(byBo, GroupChange.Removed(20, ann, bo, wasAdmin = true), base = gone).state.members)
        assertTrue(cy in view(byBo, GroupChange.Removed(20, ann, bo), base = gone).state.members, "nothing says Bo was one")
        assertTrue(cy in view(byBo, GroupChange.Removed(20, dee, bo, wasAdmin = true), base = gone).state.members, "Dee can't say it")
    }

    @Test
    fun aLeaversOwnWordDoesntMakeThemAnAdmin() =
        assertEquals(everyone - cy, view(GroupChange.Removed(10, cy, dee), GroupChange.Left(20, cy)).state.members)

    @Test
    fun aLeavingCreatorIsKnownAsOneFromTheGroupsFile() {
        val gone = base(members = everyone - ann, admins = setOf(bo))

        assertFalse(cy in view(GroupChange.Removed(10, ann, cy), GroupChange.Left(20, ann), base = gone).state.members)
    }

    @Test
    fun theFirstAdminsKeepJudgingWhenTheFilesMoveOn() {
        val changes = GroupChanges().recorded(setOf(GroupChange.Removed(10, bo, cy)), base(), me)
        val withoutBo = base(admins = setOf(ann))

        assertEquals(GroupState("File's name", everyone - cy, setOf(ann)), changes.on(withoutBo, me).state)
    }

    @Test
    fun twoAdminsLeavingAtOnceGiveEveryAppTheSameNewOne() {
        val anns = GroupChange.Left(10, ann)
        val bos = GroupChange.Left(11, bo)

        assertEquals(setOf(cy), view(anns, bos).state.admins)
        // The creator's own file already went without her.
        assertEquals(setOf(cy), view(anns, bos, base = base(members = everyone - ann, admins = setOf(bo))).state.admins)
        assertEquals("Cy's", view(anns, bos, GroupChange.Renamed(20, cy, "Cy's")).state.name)
    }

    @Test
    fun whoThePreviousAdminPickedIsTheAdminNotTheFirstByName() =
        assertEquals(setOf(dee), view(GroupChange.AdminAdded(10, bo, dee), GroupChange.Left(11, ann), GroupChange.Left(12, bo)).state.admins)

    @Test
    fun healIsAChangeToEverythingAtItsTime() {
        val healed = GroupChange.Healed(20, bo, GroupState("Healed", setOf(ann, bo, me), setOf(ann, bo)))
        val before = arrayOf(GroupChange.Added(10, ann, eve), GroupChange.Renamed(11, ann, "Old"), GroupChange.AdminAdded(12, ann, cy))

        assertEquals(healed.group, view(healed, *before).state)
        assertEquals(setOf(ann, bo, me, dee), view(healed, *before, GroupChange.Added(30, ann, dee)).state.members)
    }

    @Test
    fun healWithoutAnAdminInItChangesNothing() =
        assertNothingChanged(GroupChange.Healed(10, bo, GroupState("Healed", setOf(ann, me), setOf(bo))))

    // endregion
    // region being added

    private val group = GroupState("Theirs", setOf(ann, bo, cy, me), setOf(ann, bo))

    @Test
    fun whoNeverHadTheGroupTakesItFromAnyoneWhoAddsThem() =
        assertEquals(group, view(GroupChange.Added(10, bo, me, group), base = null).state)

    @Test
    fun whenTheFileCameFirstAnyoneInItCountsUntilAnAdminIsKnown() {
        val file = base(members = setOf(ann, bo, cy, me), admins = setOf(ann), knowsAdmins = false)

        assertEquals(group, view(GroupChange.Added(10, bo, me, group), base = file).state)
        assertEquals(file.state, view(GroupChange.Added(10, eve, me, group), base = file).state, "Eve isn't in it")
        assertEquals(file.state, view(GroupChange.Added(10, cy, me, group), base = file.copy(knowsAdmins = true)).state)
    }

    @Test
    fun beingAddedStaysCountedOnceTheAdminFileArrives() {
        val file = base(members = setOf(ann, bo, cy, me), admins = setOf(ann), knowsAdmins = false)
        val added = setOf(GroupChange.Added(10, bo, me, group))

        assertEquals(group, GroupChanges().recorded(added, file, me).on(base(admins = setOf(ann)), me).state)
        assertEquals(group, GroupChanges().recorded(added, null, me).on(base(admins = setOf(ann)), me).state)
    }

    @Test
    fun beingAddedBackStaysCountedOnceWhoDidItHasLeftAndTheFilesHaveCaughtUp() {
        val back = GroupChanges().recorded(setOf(GroupChange.Removed(10, ann, me)), base(), me)
            .recorded(setOf(GroupChange.Added(20, cy, me, group)), base(), me)
            .recorded(setOf(GroupChange.Left(30, cy)), base(), me)

        val state = back.on(base(), me).state
        assertEquals(setOf(ann, bo, me), state.members)
        assertEquals(state, back.on(base().copy(state = state), me).state)
    }

    @Test
    fun anEarlierUncalledForAddDoesntCountOnceImRemoved() {
        val cys = GroupChange.Added(10, cy, me, GroupState("Cy's", setOf(cy, me), setOf(cy)))
        val withoutMe = base(members = everyone - me)

        val changes = GroupChanges().recorded(setOf(cys), base(), me).recorded(setOf(GroupChange.Removed(20, ann, me)), withoutMe, me)

        assertEquals(withoutMe.state, changes.on(withoutMe, me).state)
    }

    @Test
    fun beingAddedBackCountsAlsoWhenTheRemovalArrivesLater() {
        val changes = GroupChanges().recorded(setOf(GroupChange.Added(20, cy, me, group)), base(), me)
            .recorded(setOf(GroupChange.Removed(10, ann, me)), base(), me)

        assertEquals(group, changes.on(base(), me).state)
    }

    @Test
    fun whoLeftOrWasRemovedCanBeAddedBackByAMemberOfTheirCopyOnly() {
        for (gone in listOf(GroupChange.Left(10, me), GroupChange.Removed(10, ann, me))) {
            assertEquals(group, view(gone, GroupChange.Added(20, cy, me, group)).state, "Cy, an admin since")
            assertFalse(me in view(gone, GroupChange.Added(20, eve, me, group)).state.members, "Eve came later")
        }
    }

    @Test
    fun aMemberWhoIsntAnAdminCantReplaceMyGroupByAddingMeAgain() =
        assertNothingChanged(GroupChange.Added(10, cy, me, GroupState("Cy's", setOf(cy, me), setOf(cy))))

    @Test
    fun todaysAddWithoutTheGroupAddsMe() {
        val removed = GroupChange.Removed(10, ann, me)

        assertEquals(base().state, view(removed, GroupChange.Added(20, ann, me)).state)
    }

    // endregion
    // region the file

    private fun roundTrip(changes: GroupChanges) = groupChangesOf(changes.toFileContent(), me)

    @Test
    fun theFileKeepsEveryKindOfChange() {
        val all = GroupChanges(
            setOf(
                GroupChange.Renamed(10, ann, "Quote \" and emoji 😀"), GroupChange.Renamed(11, ann, null), GroupChange.Renamed(12, ann, ""),
                GroupChange.Added(13, ann, eve), GroupChange.Added(14, bo, me, group), GroupChange.Removed(15, ann, cy),
                GroupChange.Removed(16, ann, bo, wasAdmin = true), GroupChange.Left(17, dee), GroupChange.AdminAdded(18, ann, cy),
                GroupChange.AdminRemoved(19, ann, cy), GroupChange.Healed(20, ann, group),
                GroupChange.Added(21, eve, me, group, GroupChange.Added.Trust.NewToUs),
                GroupChange.Added(22, eve, me, trust = GroupChange.Added.Trust.AddedBack),
            ),
            firstAdmins = setOf(ann, bo),
        )

        assertEquals(all, roundTrip(all))
        assertEquals(GroupChanges(), roundTrip(GroupChanges()))
    }

    @Test
    fun oneFileHoldsAChangeToAboutAHundredPeople() {
        fun id(n: Int) = OdinId("person-${n.toString().padStart(4, '0')}.example.com") // 23 characters
        fun changes(people: Int) = GroupChanges((1..people).map { GroupChange.Added(1_766_650_000_000 + it, ann, id(it)) }.toSet(), setOf(ann))
        fun healed(people: Int) = GroupChanges(setOf(GroupChange.Healed(1_766_650_000_000, ann, GroupState("Name", (1..people).map(::id).toSet() + ann, setOf(ann)))))
        fun fits(changes: GroupChanges) = HomebaseProtocol.fitsHeaderContent(changes.toFileContent())

        assertTrue(fits(changes(100)))
        assertTrue(fits(healed(170)))
    }

    @Test
    fun whatAnAdminDidOutlivesTheOvertakenChangesItReliesOn() {
        val history = GroupChanges(
            setOf(GroupChange.AdminAdded(10, ann, cy), GroupChange.Removed(15, cy, dee), GroupChange.AdminRemoved(20, ann, cy)),
            firstAdmins = setOf(ann, bo),
        )

        val kept = history.fitted(base(), me) { it.changes.size <= 2 }

        // Without "Cy is an admin" the one after it still says she was, so the removal of Dee stays.
        assertEquals(history.on(base(), me).state, kept.on(base(), me).state)
        assertFalse(dee in kept.on(base(), me).state.members)
    }

    // endregion
    // region any history

    /**
     * What one group's people might send, each by the group as they saw it: all of their own changes, the others' up to
     * three changes ago. Admins send what their app offers them. The others leave, or with [changedApps] send anything.
     */
    private fun randomHistory(random: Random, length: Int = 14, changedApps: Boolean = true): Set<GroupChange> {
        val sent = mutableListOf<GroupChange>()
        for (at in 1L..length) {
            val by = (everyone + eve).random(random)
            val newest = at - random.nextInt(4)
            val seen = GroupChanges(sent.filter { it.by == by || it.at < newest }.toSet(), setOf(ann, bo)).on(base(), me).state
            sent += when {
                by in seen.admins -> anAdminsChange(random, at, by, seen)
                changedApps -> anybodysChange(random, at, by, seen)
                random.nextInt(3) == 0 -> GroupChange.Left(at, by)
                else -> continue
            }
        }
        return sent.toSet()
    }

    private fun anAdminsChange(random: Random, at: Long, by: OdinId, seen: GroupState): GroupChange {
        val who = seen.members.random(random)
        val renamed = GroupChange.Renamed(at, by, "Name $at")
        return when (random.nextInt(8)) {
            0, 1 -> renamed
            2, 3 -> ((everyone + eve) - seen.members).randomOrNull(random)
                ?.let { GroupChange.Added(at, by, it, group = if (it == me) seen.copy(members = seen.members + me) else null) }
                ?: renamed
            4, 5 -> when {
                who !in seen.admins && who in everyone -> GroupChange.AdminAdded(at, by, who)
                who in seen.admins && seen.admins.size > 1 -> GroupChange.AdminRemoved(at, by, who)
                else -> renamed
            }
            6 -> if (who != by) GroupChange.Removed(at, by, who, who in seen.admins) else GroupChange.Healed(at, by, seen)
            else -> if (seen.admins.size > 1) GroupChange.Left(at, by) else GroupChange.Healed(at, by, seen)
        }
    }

    private fun anybodysChange(random: Random, at: Long, by: OdinId, seen: GroupState): GroupChange {
        val who = (everyone + eve).random(random)
        return when (random.nextInt(8)) {
            0, 1 -> GroupChange.Left(at, by)
            2 -> GroupChange.Renamed(at, by, "Name $at")
            3 -> GroupChange.Added(at, by, who, group = if (who == me) seen.copy(admins = setOf(by)) else null)
            4 -> GroupChange.Removed(at, by, who, random.nextBoolean())
            5 -> GroupChange.AdminAdded(at, by, everyone.random(random))
            6 -> GroupChange.AdminRemoved(at, by, who)
            else -> GroupChange.Healed(at, by, seen.copy(admins = setOf(by)))
        }
    }

    /** One at a time, as they come in. */
    private fun recorded(changes: List<GroupChange>, base: GroupBase? = base()) =
        changes.fold(GroupChanges()) { held, change -> held.recorded(setOf(change), base, me) }

    @Test
    fun theOrderTheyComeInDoesntMatter() {
        repeat(HISTORIES) { seed ->
            val random = Random(seed)
            val history = randomHistory(random).toList()
            val inOrder = recorded(history).on(base(), me).state

            repeat(4) {
                val late = recorded(history.shuffled(random) + history.shuffled(random).take(5))
                assertEquals(inOrder, late.on(base(), me).state, "seed $seed")
            }
        }
    }

    /**
     * An app that was offline gets the creator's newest files first, and then the messages. Two things can't be known on
     * it: what an admin did before leaving on their own, as the files no longer name them and nobody else says they were
     * one; and, in a few histories in ten thousand, who undid whom when two admins took it from each other.
     */
    @Test
    fun whoWasOfflineEndsWithTheSameGroup() {
        var same = 0
        var other = 0
        repeat(HISTORIES) { seed ->
            val history = randomHistory(Random(seed), changedApps = false)
            val online = recorded(history.toList()).on(base(), me).state
            fun adminsBefore(change: GroupChange) =
                GroupChanges(history.filter { it.at < change.at }.toSet(), setOf(ann, bo)).on(base(), me).state.admins
            val onTheirOwnWord = history.any {
                it is GroupChange.Left && it.by != ann && it.by in adminsBefore(it) || it is GroupChange.AdminRemoved && it.who == it.by ||
                    it is GroupChange.Healed && !it.group.admins.containsAll(adminsBefore(it))
            }
            if (ann !in online.admins || onTheirOwnWord) return@repeat

            val newest = base().copy(state = online)
            if (GroupChanges().recorded(history, newest, me).on(newest, me).state == online) same++ else other++
        }
        assertTrue(same > HISTORIES / 5 && other <= same / 500, "$other of ${same + other} differ")
    }

    /** The creator's app writes what it knows into the group's file and admin file. */
    @Test
    fun theGroupStaysTheSameOnceTheFilesHaveCaughtUp() {
        repeat(HISTORIES) { seed ->
            val changes = recorded(randomHistory(Random(seed)).toList())
            val group = changes.on(base(), me)

            // Only then does her app write them.
            if (ann !in group.state.admins || group.counted.any { it is GroupChange.Left && it.by == ann }) return@repeat
            assertEquals(group.state, changes.on(base().copy(state = group.state), me).state, "seed $seed")
        }
    }

    /** Dropped one at a time: the group may only change once nothing that no longer matters is left. */
    @Test
    fun droppingWhatNoLongerMattersNeverChangesTheGroup() {
        var dropped = 0
        repeat(HISTORIES) { seed ->
            val random = Random(seed)
            val base = base()
            var kept = recorded(randomHistory(random).toList())
            while (kept.changes.size > 1) {
                val before = kept.on(base, me)
                val fewer = kept.fitted(base, me) { it.changes.size < kept.changes.size }
                val gone = (kept.changes - fewer.changes).single()
                val droppable = kept.noLongerMatters(before, base, me).toList()
                assertEquals(droppable.isNotEmpty(), gone in droppable, "seed $seed: $gone")
                if (gone in droppable) {
                    assertEquals(before.state, fewer.on(base, me).state, "seed $seed: without $gone")
                    val creatorsNextFile = if (ann in before.state.admins) base.copy(state = before.state) else base
                    assertEquals(
                        kept.on(creatorsNextFile, me).state, fewer.on(creatorsNextFile, me).state,
                        "seed $seed: without $gone, once the files have caught up",
                    )
                    dropped++
                }
                kept = fewer
            }
        }
        assertTrue(dropped > HISTORIES, "the histories hold too little to drop: $dropped")
    }

    // endregion
}

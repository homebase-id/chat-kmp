package id.homebase.api.chat

import id.homebase.api.HomebaseProtocol
import id.homebase.api.common.OdinId
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    private fun files(
        members: Set<OdinId> = everyone,
        admins: Set<OdinId> = setOf(ann, bo),
        name: String = "File's name",
        knowsAdmins: Boolean = true,
    ) = GroupFiles(GroupState(name, members, admins), creator = ann, knowsAdmins)

    /** One app: takes in what arrives, and still has all it heard before. */
    private inner class App(var files: GroupFiles? = files(), val me: OdinId = this@GroupChangesTest.me) {
        val heard = mutableListOf<GroupChange>()
        var changes = GroupChanges()
        val group get() = changes.on(files)

        suspend fun hear(vararg batch: GroupChange): App {
            heard += batch
            changes = changes.withAll(batch.toList(), files, me) { heard }
            return this
        }
    }

    private suspend fun group(vararg changes: GroupChange, files: GroupFiles? = files()) = App(files).hear(*changes).group

    private suspend fun assertNothingChanged(vararg changes: GroupChange, files: GroupFiles = files()) =
        assertEquals(GroupChanges(), App(files).hear(*changes).changes)

    // region rules

    @Test
    fun theLatestNameWins() = runTest {
        assertEquals("Later", group(GroupChange.Renamed(20, bo, "Later"), GroupChange.Renamed(10, ann, "Earlier")).name)
        assertEquals("Later", App().hear(GroupChange.Renamed(20, bo, "Later")).hear(GroupChange.Renamed(10, ann, "Earlier")).group.name)
    }

    @Test
    fun atTheSameTimeOutAndNoAdminWinAndTheFirstNameByAlphabet() = runTest {
        for (pair in listOf<List<GroupChange>>(
            listOf(GroupChange.Renamed(10, bo, "A"), GroupChange.Renamed(10, ann, "B")),
            listOf(GroupChange.Removed(10, bo, cy), GroupChange.Added(10, ann, cy)),
            listOf(GroupChange.AdminRemoved(10, bo, cy), GroupChange.AdminAdded(10, ann, cy)),
        )) {
            val first = App().hear(pair[0])
            assertEquals(first.group, App().hear(pair[0]).hear(pair[1]).group)
            assertEquals(first.group, App().hear(pair[1]).hear(pair[0]).group)
        }
    }

    @Test
    fun aRenameWithoutANameByTheCreatorMeansTheFilesName() = runTest {
        val bos = GroupChange.Renamed(10, bo, "Bo's")

        assertEquals("File's name", group(bos, GroupChange.Renamed(20, ann, null)).name)
        assertEquals("Bo's", group(bos, GroupChange.Renamed(20, bo, null)).name)
    }

    private val eachRightOfAnAdmin = listOf<(OdinId) -> GroupChange>(
        { GroupChange.Added(10, it, eve) },
        { GroupChange.Removed(10, it, dee) },
        { GroupChange.AdminAdded(10, it, cy) },
        { GroupChange.AdminRemoved(10, it, ann) },
        { GroupChange.Renamed(10, it, "New") },
        { GroupChange.Healed(10, it, GroupState("Healed", setOf(bo, cy, me), setOf(bo))) },
    )

    @Test
    fun aChangeByAnAdminCounts() = runTest {
        val healed = GroupState("Healed", setOf(bo, cy, me), setOf(bo))
        val before = files().group

        assertEquals(
            listOf(
                before.copy(members = everyone + eve), before.copy(members = everyone - dee), before.copy(admins = setOf(ann, bo, cy)),
                before.copy(admins = setOf(bo)), before.copy(name = "New"), healed,
            ),
            eachRightOfAnAdmin.map { group(it(bo)) },
        )
    }

    @Test
    fun theSameByAnyoneElseChangesNothing() = runTest {
        for (change in eachRightOfAnAdmin) {
            assertNothingChanged(change(cy))
            assertNothingChanged(change(eve))
            assertNothingChanged(change(eve), files = files(admins = setOf(ann, bo, eve)))
        }
    }

    @Test
    fun anyMemberCanLeave() = runTest { assertEquals(everyone - cy, group(GroupChange.Left(10, cy)).members) }

    @Test
    fun whoLeavesOrIsRemovedStopsBeingAnAdmin() = runTest {
        for (gone in listOf(GroupChange.Left(10, bo), GroupChange.Removed(10, ann, bo))) {
            assertEquals(setOf(ann), group(gone).admins)
            val back = group(gone, GroupChange.Added(20, ann, bo))
            assertTrue(bo in back.members)
            assertEquals(setOf(ann), back.admins, "added back as a member, not as an admin")
        }
    }

    @Test
    fun someoneWhoIsntAMemberCantBeAnAdmin() = runTest {
        assertEquals(files().group, group(GroupChange.AdminAdded(10, ann, eve)))
        assertEquals(files().group, group(GroupChange.AdminAdded(10, ann, eve), GroupChange.Renamed(20, eve, "Eve's")))
    }

    @Test
    fun aChangeWaitsUntilItsSenderIsKnownAsAnAdmin() = runTest {
        val app = App().hear(GroupChange.Added(20, dee, eve), GroupChange.AdminAdded(15, cy, dee))
        assertEquals(files().group, app.group)

        app.hear(GroupChange.AdminAdded(10, ann, cy))
        assertEquals(setOf(ann, bo, cy, dee), app.group.admins, "Cy, and through her Dee")
        assertEquals(everyone + eve, app.group.members)
    }

    @Test
    fun whatAnAdminSentBeforeTheyStoppedBeingOneCountsAndWhatTheySentAfterDoesnt() = runTest {
        for (end in listOf(GroupChange.AdminRemoved(20, ann, bo), GroupChange.Left(20, bo), GroupChange.Removed(20, ann, bo))) {
            assertFalse(cy in App().hear(end).hear(GroupChange.Removed(10, bo, cy)).group.members)
            assertTrue(cy in App().hear(end).hear(GroupChange.Removed(20, bo, cy)).group.members)
        }
    }

    @Test
    fun aBatchCountsInTheOrderSent() = runTest {
        val lost = GroupChange.AdminRemoved(10, ann, bo)
        val renamed = GroupChange.Renamed(20, bo, "Bo's")

        for (batch in listOf(lost, renamed).permutations()) assertEquals("File's name", group(*batch.toTypedArray()).name)
    }

    /** The last day's messages are gone through again after every sync. */
    @Test
    fun whatSomeoneSentAfterLosingTheRoleDoesntCountTheSecondTimeEither() = runTest {
        val bos = arrayOf(GroupChange.AdminRemoved(10, ann, bo), GroupChange.Renamed(12, bo, "Bo's"), GroupChange.Left(14, bo))
        val cys = arrayOf(
            GroupChange.AdminAdded(5, ann, cy), GroupChange.AdminRemoved(10, ann, cy), GroupChange.Renamed(12, cy, "Cy's"), GroupChange.Left(14, cy),
        )

        for (history in listOf(bos, cys)) {
            val app = App().hear(*history)
            assertEquals("File's name", app.group.name)
            assertEquals(app.changes, app.hear(*history).changes)
        }
    }

    @Test
    fun anAdminWhoGaveTheRoleUpAndGotItBackKeepsTheirRename() = runTest {
        val history = listOf(
            GroupChange.Renamed(10, bo, "Bo's"), GroupChange.AdminRemoved(20, bo, bo), GroupChange.AdminAdded(30, ann, bo),
        )
        for (order in history.permutations()) {
            val app = App()
            order.forEach { app.hear(it) }
            assertEquals(GroupState("Bo's", everyone, setOf(ann, bo)), app.group, "$order")
        }
    }

    /** Offline while Bo adds Eve and Ann then removes Bo: her files may arrive before the messages, without him. */
    @Test
    fun anAdminTheFilesNoLongerNameIsStillJudgedAsOne() = runTest {
        val added = GroupChange.Added(10, bo, eve)
        val removed = GroupChange.Removed(20, ann, bo, wasAdmin = true)
        val withoutBo = files(members = everyone - bo, admins = setOf(ann))

        for (order in listOf(added, removed).permutations()) {
            for (files in listOf(files(), withoutBo)) {
                assertEquals(everyone - bo + eve, group(*order.toTypedArray(), files = files).members)
                val app = App(files)
                order.forEach { app.hear(it) }
                assertEquals(everyone - bo + eve, app.group.members)
            }
        }
        assertFalse(eve in group(added, GroupChange.Removed(20, ann, bo), files = withoutBo).members, "nothing says Bo was one")
        assertFalse(eve in group(added, GroupChange.Removed(20, dee, bo, wasAdmin = true), files = withoutBo).members, "Dee can't say it")
        assertTrue(
            eve in group(added, GroupChange.AdminRemoved(20, ann, bo), files = files(admins = setOf(ann))).members,
            "no longer an admin says the same",
        )
    }

    @Test
    fun anAdminWhoLeftIsStillJudgedAsOneOnceTheFilesNoLongerNameThem() = runTest {
        val app = App().hear(GroupChange.Left(20, bo))
        app.files = files(members = everyone - bo, admins = setOf(ann))

        assertFalse(cy in app.hear(GroupChange.Removed(10, bo, cy)).group.members)
    }

    @Test
    fun aLeaversOwnWordDoesntMakeThemAnAdmin() = runTest {
        assertEquals(everyone - cy, group(GroupChange.Removed(10, cy, dee), GroupChange.Left(20, cy)).members)
    }

    @Test
    fun twoAdminsLeavingAtOnceGiveEveryAppTheSameNewOne() = runTest {
        for (order in listOf(GroupChange.Left(10, ann), GroupChange.Left(11, bo)).permutations()) {
            val app = App()
            order.forEach { app.hear(it) }
            assertEquals(setOf(cy), app.group.admins)
            assertEquals("Cy's", app.hear(GroupChange.Renamed(20, cy, "Cy's")).group.name)
        }
    }

    @Test
    fun whoThePreviousAdminPickedIsTheAdminNotTheFirstByName() = runTest {
        assertEquals(setOf(dee), group(GroupChange.AdminAdded(10, bo, dee), GroupChange.Left(11, ann), GroupChange.Left(12, bo)).admins)
    }

    @Test
    fun nobodyIsPickedWhileTheAdminsAreOnlyAGuess() = runTest {
        for (guess in listOf(emptySet(), setOf(ann))) {
            val now = group(GroupChange.Left(10, ann), files = files(admins = guess, knowsAdmins = false))
            assertEquals(GroupState("File's name", everyone - ann, emptySet()), now)
        }
    }

    private val healed = GroupState("Healed", setOf(ann, bo, me), setOf(ann, bo))

    @Test
    fun healReplacesEverythingUpToItsTime() = runTest {
        val before = arrayOf(GroupChange.Added(10, ann, eve), GroupChange.Renamed(11, ann, "Old"), GroupChange.AdminAdded(12, ann, cy))
        val heal = GroupChange.Healed(20, bo, healed)
        val after = GroupChange.Added(30, ann, dee)

        assertEquals(healed, App().hear(*before).hear(heal).group)
        assertEquals(healed, App().hear(heal).hear(*before).group)
        assertEquals(setOf(ann, bo, me, dee), App().hear(after).hear(heal).hear(*before).group.members)
    }

    /** The price of not replaying: Bo loses the role at 10, doesn't know it, and renames at 20. */
    @Test
    fun whatSomeoneDidNotKnowingTheyLostTheRoleStaysWhereItWasHeardFirstUntilAHeal() = runTest {
        val lost = GroupChange.AdminRemoved(10, ann, bo)
        val renamed = GroupChange.Renamed(20, bo, "Bo's")
        val one = App().hear(renamed).hear(lost)
        val other = App().hear(lost).hear(renamed)
        assertEquals("Bo's", one.group.name)
        assertEquals("File's name", other.group.name)

        val heal = GroupChange.Healed(30, ann, one.group)
        assertEquals(one.hear(heal).group, other.hear(heal).group)
    }

    // endregion
    // region being added

    private val theirs = GroupState("Theirs", setOf(ann, bo, cy, me), setOf(ann, bo))

    @Test
    fun whoNeverHadTheGroupTakesItFromAnyoneWhoAddsThem() = runTest {
        assertEquals(theirs, group(GroupChange.Added(10, bo, me, theirs), files = null))
        assertEquals(theirs.copy(members = theirs.members - cy), App(files = null).hear(GroupChange.Left(20, cy)).hear(GroupChange.Added(10, bo, me, theirs)).group)
    }

    @Test
    fun whenTheFileCameFirstAnyoneInItCountsUntilAnAdminIsKnown() = runTest {
        val file = files(members = setOf(ann, bo, cy, me), admins = setOf(ann), knowsAdmins = false)

        assertEquals(theirs, group(GroupChange.Added(10, bo, me, theirs), files = file))
        assertNothingChanged(GroupChange.Added(10, eve, me, theirs), files = file)
        assertNothingChanged(GroupChange.Added(10, cy, me, theirs), files = file.copy(knowsAdmins = true))
    }

    @Test
    fun beingAddedStaysOnceTheFilesArrive() = runTest {
        val app = App(files = null).hear(GroupChange.Added(10, bo, me, theirs))
        app.files = files(admins = setOf(ann))

        assertEquals(theirs, app.hear(GroupChange.Left(20, dee)).group)
    }

    @Test
    fun whoLeftOrWasRemovedCanBeAddedBackByAMemberOfTheirCopyOnly() = runTest {
        for (gone in listOf(GroupChange.Left(10, me), GroupChange.Removed(10, ann, me))) {
            for (order in listOf(gone, GroupChange.Added(20, cy, me, theirs)).permutations()) {
                val app = App()
                order.forEach { app.hear(it) }
                assertEquals(theirs, app.group, "Cy, an admin since: $order")
            }
            assertFalse(me in group(gone, GroupChange.Added(20, eve, me, theirs)).members, "Eve came later")
        }
    }

    @Test
    fun aMemberWhoIsntAnAdminCantReplaceMyGroupByAddingMeAgain() = runTest {
        val cys = GroupChange.Added(10, cy, me, GroupState("Cy's", setOf(cy, me), setOf(cy)))

        assertNothingChanged(cys)
        assertFalse(me in group(cys, GroupChange.Removed(20, ann, me)).members)
    }

    @Test
    fun todaysAddWithoutTheGroupAddsMe() = runTest {
        assertEquals(files().group, group(GroupChange.Removed(10, ann, me), GroupChange.Added(20, ann, me)))
    }

    // endregion
    // region the file

    private fun fits(changes: GroupChanges) = HomebaseProtocol.fitsHeaderContent(changes.toFileContent())

    @Test
    fun theFileKeepsEveryKindOfLine() {
        val all = GroupChanges(
            whole = Since(5, theirs),
            name = Since(10, "Quote \" and emoji 😀"),
            people = mapOf(
                ann to PersonLine(admin = Since(11, false), adminUntil = 11),
                bo to PersonLine(member = Since(12, false), admin = Since(12, false)),
                cy to PersonLine(member = Since(14, true), admin = Since(13, false), adminUntil = 13),
                dee to PersonLine(member = Since(15, true), admin = Since(16, true)),
                eve to PersonLine(member = Since(17, false), admin = Since(18, true)),
            ),
        )

        for (changes in listOf(all, all.copy(name = Since(10, null)), all.copy(whole = null, name = null), GroupChanges())) {
            assertEquals(changes, groupChangesOf(changes.toFileContent()))
        }
    }

    @Test
    fun aFileFromBeforeItHeldTheGroupAsItIsNowIsNotAChangesFile() {
        assertFailsWith<Exception> { groupChangesOf("""{"ids":["ann.example"],"changes":[[10,0,1,"New"]]}""") }
    }

    private fun person(n: Int) = OdinId("person-${n.toString().padStart(4, '0')}.example.com") // 23 characters
    private val start = 1_766_650_000_000

    @Test
    fun oneFileHoldsAChangeToAboutAHundredPeople() {
        fun people(count: Int, line: (Long) -> PersonLine) = GroupChanges(people = (1..count).associate { person(it) to line(start + it) })

        assertTrue(fits(people(100) { PersonLine(member = Since(it, true)) }))
        assertTrue(fits(people(100) { PersonLine(member = Since(it, false), admin = Since(it, false)) }))
        val group = GroupState("Name", (1..170).map(::person).toSet() + ann, setOf(ann))
        assertTrue(fits(GroupChanges(whole = Since(start, group))))
    }

    @Test
    fun aFullFileLosesFirstWhatTheFilesSayTooThenTheOldest() {
        val everyone = (1..300).map(::person).toSet()
        val files = files(members = everyone)
        // The even ones left, the odd ones are in it as the files say.
        val full = GroupChanges(
            name = Since(start, "New"),
            people = everyone.withIndex().associate { (i, who) -> who to PersonLine(member = Since(start + i, i % 2 == 0)) },
        )

        val kept = full.fitted(files)

        assertTrue(fits(kept))
        assertEquals("New", kept.name?.value)
        assertTrue(kept.people.values.none { it.member?.value == true })
        val left = full.people.filterValues { it.member?.value == false }
        assertTrue(kept.people.size in 90 until left.size, "${kept.people.size}")
        assertEquals(left.keys.toList().takeLast(kept.people.size).toSet(), kept.people.keys)
        assertEquals(kept, kept.fitted(files))
    }

    @Test
    fun whatTheFilesSayTooGoesWithoutChangingTheGroup() {
        val same = GroupChanges(people = mapOf(cy to PersonLine(member = Since(20, true)), eve to PersonLine(member = Since(10, true))))

        val kept = same.fitted(files()) { it.people.size < 2 }

        assertEquals(setOf(eve), kept.people.keys)
        assertEquals(same.on(files()), kept.on(files()))
    }

    // endregion
    // region any history

    private class Sent(val change: GroupChange, val before: GroupState, val after: GroupState)

    /** What a group's people send when everyone knows what was sent before. Ann, the creator, stays an admin. */
    private fun randomHistory(random: Random, length: Int = 14): List<Sent> {
        var now = files().group
        return (1L..length).map { at ->
            val by = now.admins.random(random)
            val who = now.members.random(random)
            val leaver = (now.members - ann - me).randomOrNull(random)
            val newcomer = (everyone + eve - now.members).randomOrNull(random)
            val change: GroupChange = when (random.nextInt(8)) {
                0, 1 -> newcomer?.let { GroupChange.Added(at, by, it) }
                2, 3 -> if (who !in now.admins) GroupChange.AdminAdded(at, by, who) else null
                4 -> if (who in now.admins - ann) GroupChange.AdminRemoved(at, by, who) else null
                5 -> if (who != by && who != ann && who != me) GroupChange.Removed(at, by, who, wasAdmin = who in now.admins) else null
                6 -> leaver?.let { GroupChange.Left(at, it) }
                else -> if (random.nextInt(4) == 0) GroupChange.Healed(at, by, now) else null
            } ?: GroupChange.Renamed(at, by, "Name $at")
            val after = when (change) {
                is GroupChange.Added -> now.copy(members = now.members + change.who)
                is GroupChange.AdminAdded -> now.copy(admins = now.admins + change.who)
                is GroupChange.AdminRemoved -> now.copy(admins = now.admins - change.who)
                is GroupChange.Removed -> now.copy(members = now.members - change.who, admins = now.admins - change.who)
                is GroupChange.Left -> now.copy(members = now.members - change.by, admins = now.admins - change.by)
                is GroupChange.Renamed -> now.copy(name = change.name.orEmpty())
                is GroupChange.Healed -> now
            }
            Sent(change, now, after).also { now = after }
        }
    }

    @Test
    fun theOrderTheyComeInAndHowOftenDoesntMatter() = runTest {
        repeat(HISTORIES) { seed ->
            val random = Random(seed)
            val history = randomHistory(random)
            repeat(4) {
                val arriving = (history + history.shuffled(random).take(5)).shuffled(random).map { it.change }
                val app = App()
                var rest = arriving
                while (rest.isNotEmpty()) {
                    val batch = rest.take(random.nextInt(1, 4))
                    app.hear(*batch.toTypedArray())
                    rest = rest.drop(batch.size)
                }
                assertEquals(history.last().after, app.group, "seed $seed: $arriving")
            }
        }
    }

    /** An app that was offline gets the creator's files as they were after any of the changes, and then the messages. */
    @Test
    fun whoWasOfflineEndsWithTheSameGroup() = runTest {
        repeat(HISTORIES) { seed ->
            val random = Random(seed)
            val history = randomHistory(random)
            // The files may no longer name them, and nobody else says they were an admin.
            val onTheirOwnWord = history.any {
                it.change is GroupChange.Left && it.change.by in it.before.admins || it.change is GroupChange.AdminRemoved && it.change.who == it.change.by
            }
            if (onTheirOwnWord) return@repeat
            val app = App(files = files().copy(group = history.random(random).after))
            for (sent in history.shuffled(random)) app.hear(sent.change)
            assertEquals(history.last().after, app.group, "seed $seed: ${history.map { it.change }}")
        }
    }

    @Test
    fun twoDevicesOfOnePersonPutTogetherHaveTheSameGroup() = runTest {
        repeat(HISTORIES) { seed ->
            val random = Random(seed)
            val history = randomHistory(random)
            val phone = App()
            val desktop = App()
            for (sent in history) (if (random.nextBoolean()) phone else desktop).hear(sent.change)
            assertEquals(phone.changes + desktop.changes, desktop.changes + phone.changes, "seed $seed")

            for (app in listOf(phone, desktop)) {
                app.changes = phone.changes + desktop.changes
                app.hear(*history.shuffled(random).map { it.change }.toTypedArray())
                assertEquals(history.last().after, app.group, "seed $seed")
            }
        }
    }

    @Test
    fun hearingItAgainChangesNothing() = runTest {
        repeat(HISTORIES) { seed ->
            val history = randomHistory(Random(seed)).map { it.change }.toTypedArray()
            val app = App().hear(*history)
            val before = app.changes
            assertEquals(before, app.hear(*history).changes)
            assertEquals(before, before + before)
        }
    }

    // endregion

    private fun <T> List<T>.permutations(): List<List<T>> =
        if (size < 2) listOf(this) else indices.flatMap { i -> (take(i) + drop(i + 1)).permutations().map { listOf(this[i]) + it } }
}

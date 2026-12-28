package id.homebase.chat.services.convo

import id.homebase.api.chat.GROUP_CHANGES_FILE_TYPE
import id.homebase.api.chat.GroupChanges
import id.homebase.api.chat.GroupState
import id.homebase.api.chat.Since
import id.homebase.api.chat.groupAdminFileUniqueId
import id.homebase.api.chat.groupChangesUniqueId
import id.homebase.api.chat.toFileContent
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.Outbox
import id.homebase.chat.data.ConversationState
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.StatusMessage
import id.homebase.chat.services.StatusMessageData
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class GroupChangesServiceTest {

    // region what a message does

    @Test
    fun eachMessageFromAnAdminWhoIsntTheCreatorChangesTheGroup() {
        val before = GroupState("Hikers", setOf(ann, bo, cy, dee), setOf(ann, bo))
        val cases = listOf(
            renamed("Climbers") to before.copy(name = "Climbers"),
            added(eve, info("Hikers", listOf(ann, bo, cy, dee, eve), listOf(bo))) to before.copy(members = before.members + eve),
            removed(dee) to before.copy(members = before.members - dee),
            removed(ann, wasAdmin = true) to GroupState("Hikers", setOf(bo, cy, dee), setOf(bo)),
            promoted(cy) to before.copy(admins = before.admins + cy),
            demoted(ann) to before.copy(admins = setOf(bo)),
            healed(info("Healed", listOf(bo, cy), listOf(bo))) to GroupState("Healed", setOf(bo, cy), setOf(bo)),
        )
        for ((status, after) in cases) app(cy) {
            has()
            gets(message(status, bo, START))
            assertEquals(after, group(), "${status.statusMessage}")
        }
    }

    @Test
    fun theSameMessagesFromAMemberWhoIsntAnAdminChangeNothing() {
        val claims = listOf(
            renamed("Climbers"), added(eve), removed(dee), removed(ann, wasAdmin = true), promoted(dee), demoted(ann),
            healed(info("Healed", listOf(cy, dee), listOf(dee))), left(bo),
            StatusMessageData(StatusMessage.ConversationMemberDeclinedRejoin, bo),
            added(cy, info("Dee's", listOf(cy, dee), listOf(dee))),
        )
        for (status in claims) app(cy) {
            has()
            val before = group()
            gets(message(status, dee, START))
            assertEquals(before, group(), "${status.statusMessage}")
        }
    }

    @Test
    fun whoSentItIsWhomOurServerGotItFromNotWhatTheMessageSays() = app(cy) {
        has()
        val before = group()

        gets(
            message(renamed("Climbers"), sender = dee, at = START, originalAuthor = ann),
            message(removed(bo), sender = dee, at = START + 1, originalAuthor = ann),
            message(left(bo), sender = dee, at = START + 2, originalAuthor = bo),
            message(healed(info("Healed", listOf(dee, cy), listOf(dee), creator = dee)), sender = dee, at = START + 3, originalAuthor = ann),
        )

        assertEquals(before, group())
    }

    @Test
    fun aMessageThatNamesAnotherGroupChangesNeither() = app(cy) {
        has()
        val before = group()
        val other = Uuid.random()

        gets(
            message(healed(info("Healed", listOf(bo, cy), listOf(bo), of = other)), bo, START),
            message(added(eve, info("Hikers", listOf(ann, bo, cy, eve), listOf(bo), of = other)), bo, START + 1),
        )

        assertEquals(before, group())
        assertEquals(GroupChanges(), fixture.changesTo(other))
    }

    @Test
    fun leavingAndDecliningToRejoinCountFromWhoTheyName() {
        for (kind in listOf(StatusMessage.ConversationMemberLeft, StatusMessage.ConversationMemberDeclinedRejoin)) app(cy) {
            has()
            gets(message(StatusMessageData(kind, dee), dee, START))
            assertEquals(setOf(ann, bo, cy), group().members)
        }
    }

    @Test
    fun aLeaverWhoSaysTheyWereAnAdminIsntBelieved() = app(cy) {
        has()

        gets(
            message(renamed("Dee's"), dee, START),
            message(StatusMessageData(StatusMessage.ConversationMemberLeft, dee, subjectWasAdmin = true), dee, START + 1),
        )

        assertEquals("Hikers", group().name)
    }

    @Test
    fun aMessageFromMyOwnDeviceIsMine() = app(bo) {
        has()

        gets(message(renamed("No sender"), sender = null, at = START))
        assertEquals("No sender", group().name)
        gets(message(renamed("My own ID"), sender = bo, at = START + 1))
        assertEquals("My own ID", group().name)
    }

    @Test
    fun aMessageOfMineThatIsntSentYetIsLeftToWhoSendsIt() = app(bo) {
        has()
        gets(message(renamed("Not sent"), bo, START, localTags = listOf(ChatProtocol.isPendingSendTag)))
        assertEquals("Hikers", group().name)
    }

    @Test
    fun oneSentBeforeTheDateNeverCountsAndOneSentAfterItDoes() = app(cy) {
        has()

        gets(message(renamed("Before"), bo, ChatProtocol.GroupChangesCountFromMs - 1))
        assertEquals("Hikers", group().name)
        assertEquals(GroupChanges(), fixture.changesTo(groupId), "no file for it either")

        gets(message(renamed("After"), bo, ChatProtocol.GroupChangesCountFromMs))
        assertEquals("After", group().name)
    }

    @Test
    fun aRenameWithoutANameByTheCreatorMeansTheFilesName() = app(cy) {
        has()
        gets(message(renamed("Climbers"), bo, START))
        has(name = "The creator's", updated = START + 5)
        assertEquals("Climbers", group().name)

        gets(message(renamed(null), ann, START + 10))
        assertEquals("The creator's", group().name)
    }

    @Test
    fun aChangeWaitsForItsSenderToBeKnownAsAnAdmin() = app(cy) {
        has(admins = listOf(ann))
        gets(message(removed(dee), bo, START + 1))
        assertTrue(dee in group().members)

        gets(message(promoted(bo), ann, START))
        assertFalse(dee in group().members)
    }

    @Test
    fun aChangeCountsOnceTheAdminFileNamesItsSender() = app(cy) {
        has(admins = listOf(ann))
        gets(message(removed(dee), bo, START + 1))

        has(admins = listOf(ann, bo), updated = START + 2)
        changes.lookAgain(groupId)

        assertFalse(dee in group().members)
    }

    /** Offline while Bo, an admin, adds Eve and Ann then removes him; her files may come before the messages. */
    @Test
    fun whatARemovedAdminDidBeforeStaysDoneForWhoWasOffline() {
        val added = message(added(eve), bo, START)
        val removed = message(removed(bo, wasAdmin = true), ann, START + 1)
        val after = GroupState("Hikers", setOf(ann, cy, dee, eve), setOf(ann))

        for (filesFirst in listOf(true, false)) for (order in listOf(listOf(added, removed), listOf(removed, added))) {
            suspend fun GroupTestApp.newFiles() = has(members = listOf(ann, cy, dee), admins = listOf(ann), updated = START + 2)
            app(cy) {
                if (filesFirst) newFiles() else has()
                syncs(*order.toTypedArray())
                if (!filesFirst) newFiles()
                assertEquals(after, group(), "synced, files first: $filesFirst")
            }
            app(cy) {
                if (filesFirst) newFiles() else has()
                order.forEach { gets(it) }
                if (!filesFirst) newFiles()
                assertEquals(after, group(), "one by one, files first: $filesFirst")
            }
        }
    }

    @Test
    fun aSyncedBatchIsTakenInInTheOrderSent() = app(cy) {
        has()
        // Our server got them the other way round.
        val lost = message(demoted(bo), ann, START)
        syncs(
            message(renamed("Climbers"), bo, START + 1),
            lost.copy(fileMetadata = lost.fileMetadata.copy(created = UnixTimeUtc(START + 2))),
        )

        assertEquals("Hikers", group().name)
    }

    @Test
    fun oldStyleGroupsAreLeftAlone() = app(cy) {
        val content = ConversationAppDataJson(title = "Old", recipients = listOf(ann, bo, cy))
        fixture.insertHomebaseFile(file(groupId, ChatProtocol.ConversationFileType, OdinSystemSerializer.serialize(content), ann, START))

        gets(message(renamed("New"), ann, START))

        assertNull(changesFile())
        assertEquals(GroupChanges(), fixture.changesTo(groupId))
    }

    // endregion
    // region being added

    private val theirs = info("Hikers", listOf(ann, bo, cy, dee), listOf(ann, bo))

    @Test
    fun someoneAddedByAnAdminWhoIsntTheCreatorKnowsAllAdmins() = app(cy) {
        // Today's file: made by our server from Bo's update, and no admin file with it.
        has(admins = null)
        assertEquals(setOf(ann), group().admins)

        gets(message(added(cy, theirs), bo, START))

        assertEquals(GroupState("Hikers", setOf(ann, bo, cy, dee), setOf(ann, bo)), group())
    }

    @Test
    fun theMessageCanComeBeforeTheGroupsFile() = app(cy) {
        gets(message(added(cy, theirs), bo, START))
        fixture.optimisticWriter.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, groupId, listOf(bo, cy), isGroup = true)
        assertEquals(setOf(ann, bo), group().admins)

        has(admins = null, updated = START + 1)
        assertEquals(GroupState("Hikers", setOf(ann, bo, cy, dee), setOf(ann, bo)), group())
    }

    @Test
    fun whoWasRemovedIsBackAndWhoLeftIsAskedFirst() {
        app(cy) {
            has()
            gets(message(removed(cy), ann, START))
            assertEquals(ConversationState.Removed, state())
            gets(message(added(cy, theirs), dee, START + 1))
            assertEquals(ConversationState.Active, state())
            assertEquals(setOf(ann, bo), group().admins)
        }
        app(cy) {
            has(localTags = listOf(ChatProtocol.ConversationLeftTag))
            gets(message(left(cy), cy, START))
            assertEquals(ConversationState.Left, state())
            gets(message(added(cy, theirs), bo, START + 1))
            assertEquals(ConversationState.RejoinPending, state())
        }
    }

    @Test
    fun aStrangerCantAddMeBack() = app(cy) {
        has()
        gets(message(removed(cy), ann, START), message(added(cy, info("Eve's", listOf(cy, eve), listOf(eve))), eve, START + 1))
        assertEquals(ConversationState.Removed, state())
    }

    // endregion
    // region the files

    @Test
    fun aFreshSignInHasTheGroupFromFilesOlderThanItsMessages() = runTest {
        val old = START + DAY_MS
        val server = OwnServer()
        GroupTestApp(cy).use { phone ->
            phone.start(this).has(admins = listOf(ann, bo), updated = START)
            phone.gets(message(removed(dee), bo, old), message(promoted(cy), bo, old + 1))
            server.takesFrom(phone)

            GroupTestApp(cy).use { web ->
                web.start(this).has(admins = listOf(ann, bo), updated = START)
                server.syncsTo(web)
                assertEquals(phone.group(), web.group())
                assertEquals(GroupState("Hikers", setOf(ann, bo, cy), setOf(ann, bo, cy)), web.group())
            }
        }
    }

    @Test
    fun syncedMessagesAreTakenInOnceAndFromTheDateOn() = app(cy) {
        has()
        fixture.insertHomebaseFile(message(renamed("Too old"), bo, ChatProtocol.GroupChangesCountFromMs - DAY_MS))
        assertEquals(emptySet(), changes.takeInSynced(isAll = true))

        // Now, not a fixed day: the next look goes back a day from the last one.
        fixture.insertHomebaseFile(message(renamed("While closed"), bo, UnixTimeUtc.now().milliseconds))
        assertEquals(setOf(groupId), changes.takeInSynced(isAll = true))
        assertEquals("While closed", group().name)
        assertEquals(emptySet(), changes.takeInSynced(isAll = true))
    }

    @Test
    fun twoDevicesOfOnePersonThatSaveAtOnceEndWithTheSameGroup() = runTest {
        val server = OwnServer()
        GroupTestApp(cy).use { phone ->
            GroupTestApp(cy).use { desktop ->
                phone.start(this).has()
                desktop.start(this).has()
                // Each has only its own so far, and both make the file.
                phone.gets(message(renamed("Climbers"), bo, START))
                desktop.gets(message(removed(dee), bo, START + 1))
                server.takesFrom(phone)
                server.takesFrom(desktop)
                assertEquals(1, server.refused)

                var rounds = 0
                while (phone.sends() || desktop.sends() || phone.changesFile()?.fileMetadata?.versionTag != server.stored?.fileMetadata?.versionTag) {
                    assertTrue(++rounds < 5, "the two keep saving over each other")
                    server.syncsTo(phone)
                    server.syncsTo(desktop)
                    // Both change it again on the version they have.
                    if (rounds == 1) {
                        phone.gets(message(promoted(cy), bo, START + 2))
                        desktop.gets(message(added(eve), bo, START + 3))
                    }
                    server.takesFrom(phone)
                    server.takesFrom(desktop)
                    server.syncsTo(phone)
                    server.syncsTo(desktop)
                }

                val all = GroupState("Climbers", setOf(ann, bo, cy, eve), setOf(ann, bo, cy))
                assertEquals(all, phone.group())
                assertEquals(all, desktop.group())
                assertEquals(phone.changesFile()?.fileMetadata?.appData?.content, desktop.changesFile()?.fileMetadata?.appData?.content)
                assertTrue(GroupChangesReader(phone.fixture.credentialsManager, phone.fixture.dbm).unsent().isEmpty())
                assertTrue(GroupChangesReader(desktop.fixture.credentialsManager, desktop.fixture.dbm).unsent().isEmpty())
            }
        }
    }

    private suspend fun GroupTestApp.sends() = queued(listOf(groupChangesUniqueId(groupId))).isNotEmpty()

    /** Ours is on its way while the file of the device that was first arrives here. */
    @Test
    fun aCreateThatIsBeingSentWhenAnotherDevicesFileArrivesLosesNothing() = runTest {
        val server = OwnServer()
        GroupTestApp(cy).use { phone ->
            GroupTestApp(cy).use { desktop ->
                phone.start(this).has()
                desktop.start(this).has()
                phone.gets(message(renamed("Climbers"), bo, START))
                val onItsWay = assertNotNull(server.sending(phone))
                desktop.gets(message(removed(dee), bo, START + 1))
                server.takesFrom(desktop)

                server.syncsTo(phone)
                server.takes(phone, onItsWay)
                assertEquals(1, server.refused)
                assertTrue(phone.sends(), "the update that took its place")
                server.takesFrom(phone)
                server.syncsTo(desktop)

                assertEquals(1, server.refused)
                assertEquals(GroupState("Climbers", setOf(ann, bo, cy), setOf(ann, bo)), desktop.group())
            }
        }
    }

    /** They hear, send and sync in any order, and a send can arrive after what came later. */
    @Test
    fun twoDevicesLoseNothingWhateverComesInBetween() = runTest {
        val heard = listOf(
            message(renamed("Climbers"), bo, START), message(removed(dee), bo, START + 1), message(promoted(cy), ann, START + 2),
            message(added(eve), cy, START + 3), message(demoted(bo), ann, START + 4), message(renamed("Runners"), cy, START + 5),
        )
        repeat(40) { seed ->
            val random = Random(seed)
            val server = OwnServer()
            val apps = List(2) { GroupTestApp(cy).start(this).has() }
            try {
                val onTheirWay = arrayOfNulls<Outbox>(2)
                val unheard = List(2) { heard.shuffled(random).toMutableList() }
                repeat(30) {
                    val i = random.nextInt(2)
                    when (random.nextInt(4)) {
                        0 -> unheard[i].removeFirstOrNull()?.let { apps[i].gets(it) }
                        1 -> if (onTheirWay[i] == null) onTheirWay[i] = server.sending(apps[i])
                        2 -> onTheirWay[i]?.let { server.takes(apps[i], it); onTheirWay[i] = null }
                        else -> server.syncsTo(apps[i])
                    }
                }
                for (i in 0..1) {
                    onTheirWay[i]?.let { server.takes(apps[i], it) }
                    unheard[i].forEach { apps[i].gets(it) }
                }
                var rounds = 0
                do {
                    assertTrue(++rounds < 6, "seed $seed: they keep saving")
                    apps.forEach { server.syncsTo(it); server.takesFrom(it) }
                    apps.forEach { server.syncsTo(it) }
                } while (apps.any { it.sends() || GroupChangesReader(it.fixture.credentialsManager, it.fixture.dbm).unsent().isNotEmpty() })

                val all = GroupState("Runners", setOf(ann, bo, cy, eve), setOf(ann, cy))
                for (app in apps) assertEquals(all, app.group(), "seed $seed")
                assertEquals(apps[0].fixture.changesTo(groupId), apps[1].fixture.changesTo(groupId), "seed $seed")
            } finally {
                apps.forEach { it.close() }
            }
        }
    }

    @Test
    fun aRefusedSaveWaitsForTheNewerFileInsteadOfTryingAgain() = runTest {
        val server = OwnServer()
        GroupTestApp(cy).use { phone ->
            phone.start(this).has()
            phone.gets(message(renamed("One"), bo, START))
            server.takesFrom(phone)
            server.syncsTo(phone)
            // Another device got in between.
            server.stored = server.stored!!.let { it.copy(fileMetadata = it.fileMetadata.copy(versionTag = Uuid.random(), updated = UnixTimeUtc(START + 9))) }
            phone.gets(message(renamed("Two"), bo, START + 1))
            server.takesFrom(phone)

            assertEquals(1, server.refused)
            assertFalse(phone.sends(), "on the version we have it would only be refused again")
            server.syncsTo(phone)
            assertTrue(phone.sends())
            server.takesFrom(phone)
            assertEquals(1, server.refused)
            assertEquals("Two", phone.group().name)
        }
    }

    @Test
    fun clearingTheChatDoesntTakeTheChangesWithIt() = app(cy) {
        has()
        gets(message(renamed("Climbers"), bo, START))
        val server = OwnServer()
        server.takesFrom(this)

        // The server deletes everything with the conversation's id for a groupId.
        assertNull(server.stored?.fileMetadata?.appData?.groupId)
        assertEquals(groupId, server.stored?.changedConversationId())
    }

    @Test
    fun aFileFromBeforeItHeldTheGroupAsItIsNowReadsAsEmpty() = app(cy) {
        has()
        val old = """{"ids":["bo.test"],"changes":[[$START,0,1,"Old"]]}"""
        fixture.insertHomebaseFile(file(groupChangesUniqueId(groupId), GROUP_CHANGES_FILE_TYPE, old, null, START, tags = listOf(groupId)))
        assertEquals("Hikers", group().name)

        gets(message(renamed("Climbers"), bo, START + 1))
        assertEquals("Climbers", group().name)
        val server = OwnServer().apply { stored = changesFile() }
        server.takesFrom(this)
        assertEquals(0, server.refused, "written over")
    }

    /** The list reads them all at once, a single row its own. */
    @Test
    fun theListHasTheSameGroupAsTheRowOnItsOwn() = app(cy) {
        val reader = GroupChangesReader(fixture.credentialsManager, fixture.dbm)
        suspend fun check() {
            val file = assertNotNull(file(groupId))
            assertEquals(group(), reader.loadAll(listOf(file)).getValue(groupId).state)
        }
        has(admins = null)
        check()
        has(updated = START + 1)
        check()
        gets(message(renamed("Climbers"), bo, START))
        check()
        val server = OwnServer()
        server.takesFrom(this)
        server.syncsTo(this)
        assertEquals(emptyMap(), reader.unsent())
        check()
    }

    // endregion
    // region only our own file counts

    private suspend fun changesFileOf(who: OdinId?, name: String, author: OdinId? = who) = file(
        groupChangesUniqueId(groupId), GROUP_CHANGES_FILE_TYPE, GroupChanges(name = Since(START, name)).toFileContent(), who, START,
        tags = listOf(groupId), originalAuthor = author,
    )

    @Test
    fun onlyOurOwnFileCounts() {
        for ((sender, author) in listOf(dee to dee, dee to null, null to dee, cy to dee, dee to cy)) app(cy) {
            has()
            fixture.insertHomebaseFile(changesFileOf(sender, "Dee's", author))
            assertEquals("Hikers", group().name, "sender $sender, author $author")
            val inList = GroupChangesReader(fixture.credentialsManager, fixture.dbm).loadAll(listOf(assertNotNull(file(groupId))))
            assertEquals("Hikers", inList.getValue(groupId).state?.name, "in the list: sender $sender, author $author")
        }
        for ((sender, author) in listOf(cy to cy, cy to null, null to null)) app(cy) {
            has()
            fixture.insertHomebaseFile(changesFileOf(sender, "Ours", author))
            assertEquals("Ours", group().name, "sender $sender, author $author")

            // One that's only tagged like it.
            val tagged = changesFileOf(dee, "Dee's")
            fixture.insertHomebaseFile(tagged.copy(fileMetadata = tagged.fileMetadata.let { it.copy(appData = it.appData.copy(uniqueId = Uuid.random())) }))
            val inList = GroupChangesReader(fixture.credentialsManager, fixture.dbm).loadAll(listOf(assertNotNull(file(groupId))))
            assertEquals("Ours", inList.getValue(groupId).state?.name, "in the list")
        }
    }

    @Test
    fun ourOwnTakesThePlaceOfAnother() = app(cy) {
        has()
        val other = changesFileOf(dee, "Dee's")
        fixture.insertHomebaseFile(other)
        gets(message(removed(ann, wasAdmin = true), bo, START + 1))
        gets(message(renamed("Climbers"), bo, START + 2))

        assertEquals(GroupState("Climbers", setOf(bo, cy, dee), setOf(bo)), group())
        val rows = fixture.drainOutboxInDependencyOrder()
        assertEquals(listOf(DriveOutboxUploader.DeleteFile, DriveOutboxUploader.UploadNewFile), rows.map { it.uploadType })
        assertEquals(rows[0].uniqueId, rows[1].dependencyUniqueId, "ours is refused while the other is there")
        val delete = assertNotNull(rows[0].asHardDeleteRequestOrNull())
        assertEquals(listOf(other.fileId), delete.fileIds)
        assertNull(delete.recipients)
    }

    /** Ours was sent, and counted as sent, before the other arrived here. */
    @Test
    fun ourOwnIsSentAgainWhenAnotherWasInItsPlace() = app(cy) {
        has()
        gets(message(renamed("Climbers"), bo, START))
        fixture.drainOutbox()

        val other = changesFileOf(dee, "Dee's")
        fixture.insertHomebaseFile(other)
        changes.arrived(listOf(other))

        assertEquals("Climbers", group().name)
        assertEquals(
            listOf(DriveOutboxUploader.DeleteFile, DriveOutboxUploader.UploadNewFile),
            fixture.drainOutboxInDependencyOrder().map { it.uploadType },
        )
    }

    @Test
    fun anotherFileIsLeftAloneWhenWeHaveNothingToSave() = app(cy) {
        has()
        val other = changesFileOf(dee, "Dee's")
        fixture.insertHomebaseFile(other)
        changes.arrived(listOf(other))

        assertEquals(emptyList(), fixture.drainOutbox())
    }

    // endregion
    // region what came late

    /** Rounds end early when the network goes; the next one brings the rest, which our server may have had for long. */
    @Test
    fun aSyncThatStoppedHalfwayDoesntSkipWhatItLeftBehind() = app(cy) {
        val position = Uuid.random()
        suspend fun scan(isAll: Boolean) =
            scanSyncedStatusMessages(fixture.dbm, fixture.testIdentityId, fixture.chatDriveId, position, atFirst = null, isAll) { it.size }
        val longAgo = START - 30 * DAY_MS
        fixture.insertHomebaseFile(message(removed(dee), bo, longAgo))
        assertEquals(1, scan(isAll = false), "takes in what there is")

        fixture.insertHomebaseFile(message(renamed("Climbers"), bo, longAgo + 1))
        assertEquals(2, scan(isAll = true))
        assertEquals(0, scan(isAll = true))
    }

    @Test
    fun aPageOfOlderMessagesIsLookedAt() = app(cy) {
        has()
        fixture.insertHomebaseFile(message(renamed("Climbers"), bo, START))

        assertTrue(changes.lookAgain(groupId))
        assertEquals("Climbers", group().name)
        assertFalse(changes.lookAgain(groupId), "nothing new")
    }

    @Test
    fun whatCameBeforeTheGroupsFileCountsOnceItArrives() = app(cy) {
        gets(message(renamed("Climbers"), ann, START))
        has(admins = null)
        assertEquals("Hikers", group().name)

        changes.arrived(listOf(assertNotNull(file(groupId))))

        assertEquals("Climbers", group().name)
    }

    @Test
    fun whatCameBeforeTheGroupsFileCountsOnceItReplacesAStandIn() {
        for (live in listOf(true, false)) app(cy) {
            fixture.optimisticWriter.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, groupId, listOf(bo, cy), isGroup = true)
            // Names who runs it, but it's only our guess.
            fixture.optimisticWriter.writeLocalOnlyAdminPlaceholder(fixture.chatDriveId, groupId, listOf(cy))
            gets(message(renamed("Climbers"), ann, START).gotLongAgo())
            changes.arrived(listOf(assertNotNull(file(groupId))))
            syncs()
            for (id in listOf(groupId, groupAdminFileUniqueId(groupId))) {
                fixture.dbm.driveMainIndex.deleteBy(fixture.testIdentityId, fixture.chatDriveId, assertNotNull(file(id)).fileId)
            }
            has(admins = null)
            assertEquals("Hikers", group().name)

            if (live) changes.arrived(listOf(assertNotNull(file(groupId)))) else syncs()

            assertEquals("Climbers", group().name, "live: $live")
        }
    }

    /** The files come one by one, and only the last one names Bo. */
    @Test
    fun aGroupWaitsUntilItsAdminFileIsHere() = app(cy) {
        gets(message(renamed("Climbers"), bo, START))
        has(admins = null)
        changes.arrived(listOf(assertNotNull(file(groupId))))
        assertEquals("Hikers", group().name)

        has(updated = START + 1)
        changes.arrived(listOf(assertNotNull(file(groupAdminFileUniqueId(groupId)))))

        assertEquals("Climbers", group().name)
        assertEquals(emptySet(), GroupChangesReader(fixture.credentialsManager, fixture.dbm).waiting())
    }

    @Test
    fun theLastMemberWhoLeavesHasLeft() = app(cy) {
        has()
        gets(message(promoted(cy), ann, START + 1), message(left(dee), dee, START + 2), message(left(ann), ann, START + 3), message(left(bo), bo, START + 4))
        assertEquals(GroupState("Hikers", setOf(cy), setOf(cy)), group())

        service.leaveGroup(groupId, forceLocalOnly = true)

        assertEquals(ConversationState.Left, state())
        assertEquals(GroupState("Hikers", emptySet(), emptySet()), group())
    }

    /** A list that didn't name him was here first, so nothing of the group waits any more. */
    @Test
    fun aLaterAdminFileThatNamesTheSenderMakesTheirChangeCount() = app(cy) {
        has(admins = listOf(ann))
        gets(message(removed(dee), bo, START + 1))
        syncs()
        assertEquals(emptySet(), GroupChangesReader(fixture.credentialsManager, fixture.dbm).waiting())

        has(admins = listOf(ann, bo), updated = START + 2)
        changes.arrived(listOf(assertNotNull(file(groupAdminFileUniqueId(groupId)))))

        assertFalse(dee in group().members)
    }

    /** Older than what a sync looks back at. */
    private fun HomebaseFile.gotLongAgo() = copy(fileMetadata = fileMetadata.copy(created = UnixTimeUtc(START - 30 * DAY_MS)))

    /** The app was closed in between. */
    @Test
    fun aRefusedChangeIsRememberedUntilTheRealFilesCome() = app(cy) {
        gets(message(renamed("Climbers"), ann, START).gotLongAgo())
        syncs()

        val restarted = GroupChangesService(fixture.credentialsManager, fixture.dbm, fixture.outboxSync)
        has(admins = null)
        assertEquals(emptySet(), restarted.takeInSynced(isAll = false), "its files may still be on their way")
        assertEquals(setOf(groupId), restarted.takeInSynced(isAll = true))

        assertEquals("Climbers", group().name)
    }

    /** Not by loading one on its own, as a notification does, nor the list, nor when their files come again. */
    @Test
    fun aGroupWithNothingRefusedIsntLookedAt() = app(cy) {
        val other = Uuid.random()
        has()
        has(other)
        fixture.insertHomebaseFile(message(renamed("Climbers"), bo, START))
        fixture.insertHomebaseFile(message(renamed("Climbers"), bo, START, conversationId = other))
        val files = listOf(assertNotNull(file(groupId)), assertNotNull(file(other)))

        val reader = GroupChangesReader(fixture.credentialsManager, fixture.dbm)
        reader.load(groupId)
        reader.loadAll(files)
        changes.arrived(files)

        assertEquals("Hikers", group().name)
        assertEquals("Hikers", group(other).name)
    }

    @Test
    fun oneGroupThatFailsWaitsAndDoesntStopTheOthers() {
        for (live in listOf(true, false)) app(cy) {
            val ids = List(3) { Uuid.random() }
            ids.forEach { gets(message(renamed("Climbers"), ann, START, conversationId = it)) }
            ids.forEach { has(it, admins = null) }
            val files = ids.map { assertNotNull(file(it)) }

            fixture.whileKeyValueWritesFail(UNSENT_GROUP_CHANGES_KEY, naming = ids[1].toString()) {
                if (live) changes.arrived(files) else syncs()
            }
            assertEquals(listOf("Climbers", "Hikers", "Climbers"), ids.map { group(it).name }, "live: $live")

            if (live) changes.arrived(files) else syncs()
            assertEquals("Climbers", group(ids[1]).name, "live: $live")
        }
    }

    // endregion
    // region what fails

    @Test
    fun whatFailsDoesntStopTheEventsAfterIt() = app(cy) {
        has()
        val adminFile = assertNotNull(file(groupAdminFileUniqueId(groupId)))
        fixture.whileKeyValueWritesFail {
            assertEquals(emptySet(), gets(message(renamed("Climbers"), bo, START)))
            assertEquals(emptySet(), syncs())
            assertEquals(setOf(groupId), changes.arrived(listOf(adminFile)), "shown all the same")
        }
        assertEquals("Hikers", group().name)

        syncs()
        assertEquals("Climbers", group().name)
        assertTrue(sends())
    }

    @Test
    fun beingCancelledIsNoFailure() = app(cy) { scope ->
        has()
        gets(message(renamed("Climbers"), dee, START))
        val adminFile = assertNotNull(file(groupAdminFileUniqueId(groupId)))
        val calls = listOf<suspend () -> Unit>(
            { changes.receive(listOf(message(renamed("Climbers"), bo, START))) },
            { changes.arrived(listOf(adminFile)) },
            { changes.takeInSynced(isAll = true) },
        )
        for ((i, call) in calls.withIndex()) {
            var returned = false
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                coroutineContext.cancel()
                call()
                returned = true
            }.join()
            assertFalse(returned, "call $i")
        }
    }

    // endregion
    // region nobody left

    @Test
    fun aGroupEverybodyLeftIsLeftOrRemoved() {
        for ((localTags, expected) in listOf(listOf(ChatProtocol.ConversationLeftTag) to ConversationState.Left, emptyList<Uuid>() to ConversationState.Removed)) app(cy) {
            has(members = listOf(ann, cy), admins = listOf(ann), localTags = localTags)
            gets(message(left(ann), ann, START), message(left(cy), cy, START + 1))

            assertEquals(GroupState("Hikers", emptySet(), emptySet()), group())
            assertEquals(expected, state())
        }
    }

    /** That one is broken, and is recovered. */
    @Test
    fun aFileThatNamesNobodyIsInvalid() = app(cy) {
        has(members = emptyList(), admins = null)
        assertEquals(ConversationState.Invalid, state())
    }

    // endregion
    // region today's app

    /** Today's app says neither the new name nor the group, and nothing about a removed admin. */
    @Test
    fun todaysMessagesFromAnAdminAreUnderstood() = app(cy) {
        has()
        gets(
            message(added(eve), bo, START),
            message(removed(dee), bo, START + 1),
            message(renamed(null), bo, START + 2),
            message(left(bo), bo, START + 3),
        )
        assertEquals(GroupState("Hikers", setOf(ann, cy, eve), setOf(ann)), group())
    }

    // endregion
}

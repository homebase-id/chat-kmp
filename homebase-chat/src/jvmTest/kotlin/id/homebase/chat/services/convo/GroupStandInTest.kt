package id.homebase.chat.services.convo

import id.homebase.api.chat.GroupState
import id.homebase.api.chat.groupAdminFileUniqueId
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.ConversationState
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.NO_GROUP_CREATOR
import id.homebase.chat.services.StatusMessage
import id.homebase.upload.EMPTY_BUNDLE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest

/** An app that misses a group's files has only stand-ins for them, which name its own person as their author. */
class GroupStandInTest {

    private val hikers = GroupState("Hikers", setOf(ann, bo, cy, dee), setOf(ann, bo))

    private suspend fun GroupTestApp.hasStandIns(adminFile: Boolean = true) = apply {
        val writer = fixture.optimisticWriter
        writer.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, groupId, hikers.members.toList(), isGroup = true, title = hikers.name)
        if (adminFile) writer.writeLocalOnlyAdminPlaceholder(fixture.chatDriveId, groupId, hikers.admins.toList())
    }

    private suspend fun GroupTestApp.heals() = fixture.buildHealService(service).healGroupDistribution(groupId)

    /** The last one [this] sent, handled as when it comes in live. */
    private suspend fun GroupTestApp.lastTo(other: GroupTestApp): HomebaseFile {
        val sent = fixture.statusMessageSender.calls.last()
        val message = message(sent.statusMessage, me, assertNotNull(sent.userDate).milliseconds)
        other.gets(message)
        other.fixture.buildHealService(other.service).handleIncomingHealRequest(sent.statusMessage, me, message)
        return message
    }

    private suspend fun GroupTestApp.files() = listOf(file(groupId), file(groupAdminFileUniqueId(groupId)))

    @Test
    fun itsHealNamesNoCreatorAndNobodyLosesTheCreatorsFiles() = runTest {
        GroupTestApp(bo).use { bos -> GroupTestApp(cy).use { cys ->
            bos.start(this).hasStandIns()
            cys.start(this).has(name = "Cy's old name", members = listOf(ann, bo, cy))
            val anns = cys.files()

            val result = bos.heals()

            assertFalse(result.mainHealed || result.adminHealed)
            assertEquals(emptyList(), bos.queued())
            val sent = bos.fixture.statusMessageSender.calls.single()
            assertNull(sent.recipientOverride, "to every member")
            val info = assertNotNull(sent.statusMessage.groupHeal)
            assertEquals(NO_GROUP_CREATOR, info.canonicalOriginalAuthor)
            assertFalse(NO_GROUP_CREATOR in info.canonicalParticipants + info.canonicalAdmins.orEmpty())

            bos.lastTo(cys)

            assertEquals(anns, cys.files())
            assertEquals(emptyList(), cys.fixture.drainOutbox().mapNotNull { it.asHardDeleteRequestOrNull() })
            assertEquals(hikers, cys.group())
        } }
    }

    /** The app before this handles a heal only from the creator it names. */
    @Test
    fun todaysAppRefusesAHealThatNamesNoCreator() = app(bo) {
        hasStandIns()
        heals()

        val sent = OdinSystemSerializer.serialize(fixture.statusMessageSender.calls.single().statusMessage)
        val named = OdinSystemSerializer.deserialize<TodaysStatus>(sent).groupHeal?.canonicalOriginalAuthor

        assertNotEquals(me, assertNotNull(named, "it can't read one without"))
    }

    /** Nothing in it says whose files they'd be. */
    @Test
    fun whoMissesTheFilesGetsNothingFromIt() = runTest {
        GroupTestApp(bo).use { bos -> GroupTestApp(cy).use { cys ->
            bos.start(this).hasStandIns()
            cys.start(this)
            bos.heals()

            bos.lastTo(cys)

            assertEquals(listOf(null, null), cys.files())
            assertEquals(emptyList(), cys.fixture.drainOutbox())
        } }
    }

    @Test
    fun aRenameAndAnAddSendMessagesAndNoFiles() = app(bo) {
        hasStandIns()

        service.updateConversation(groupId, "Climbers")
        service.updateGroupMembers(groupId, add = listOf(eve), remove = listOf(dee))
        service.updateAdmins(groupId, add = listOf(cy))

        val sent = fixture.statusMessageSender.calls
        assertEquals(
            listOf(
                StatusMessage.ConversationTitleUpdated, StatusMessage.ConversationMemberRemoved,
                StatusMessage.ConversationMemberAdded, StatusMessage.ConversationAdminAdded,
            ),
            sent.map { it.statusMessage.statusMessage },
        )
        assertEquals(sent[1].messageUniqueId, sent[2].previousMessageUniqueId)
        assertEquals(NO_GROUP_CREATOR, sent[2].statusMessage.groupHeal?.canonicalOriginalAuthor)
        assertEquals(emptyList(), queued())
        assertEquals(GroupState("Climbers", setOf(ann, bo, cy, eve), setOf(ann, bo, cy)), group())
    }

    @Test
    fun aNewPhotoFailsAndTakesTheNewNameWithIt() = app(bo) {
        hasStandIns()

        assertFailsWith<GroupFileMissingException> { service.updateConversation(groupId, "Climbers", EMPTY_BUNDLE) }

        assertEquals(emptyList(), fixture.statusMessageSender.calls)
        assertEquals(emptyList(), queued())
        assertEquals(hikers, group())
    }

    @Test
    fun whoLeavesFromAStandInHasLeft() = app(bo) {
        hasStandIns()

        service.leaveGroup(groupId)

        assertEquals(ConversationState.Left, state())
        assertEquals(emptyList(), queued())
    }

    /** Nothing in it says who runs the group. */
    @Test
    fun whoLeftIsntAskedToRejoinByAStandInWithoutAdmins() = app(bo) {
        hasStandIns(adminFile = false)
        gets(message(left(bo), bo, START))
        fixture.optimisticWriter.updateLocalTags(fixture.chatDriveId, groupId, listOf(ChatProtocol.ConversationLeftTag))

        assertEquals(ConversationState.Left, state())
    }

    @Test
    fun aStandInWithoutAdminsDoesntMakeItsOwnPersonOne() = app(bo) {
        hasStandIns(adminFile = false)
        assertEquals(hikers.copy(admins = emptySet()), group())

        gets(message(left(ann), ann, START))
        assertEquals(GroupState("Hikers", setOf(bo, cy, dee), emptySet()), group(), "and nobody is picked for want of one")

        assertFalse(heals().didAnything)
        assertFailsWith<IllegalStateException> { service.updateConversation(groupId, "Climbers") }
        assertFailsWith<IllegalStateException> { service.updateGroupMembers(groupId, add = listOf(eve)) }
        assertFailsWith<IllegalStateException> { service.updateAdmins(groupId, add = listOf(cy)) }
        assertEquals(emptyList(), fixture.statusMessageSender.calls)
        assertEquals(emptyList(), queued())
    }

    @Test
    fun itsAdminsAreThereOnceItLearnsThem() {
        app(bo) {
            hasStandIns(adminFile = false)
            fixture.insertHomebaseFile(
                file(groupAdminFileUniqueId(groupId), ChatProtocol.ConversationAdminFileType,
                    OdinSystemSerializer.serialize(ConversationAdminInfo(listOf(ann, bo))), ann, START, groupId = groupId),
            )
            assertEquals(hikers, group())
        }
        app(bo) {
            hasStandIns(adminFile = false)
            gets(message(added(bo, info("Hikers", hikers.members.toList(), listOf(ann, bo))), ann, START))
            assertEquals(hikers, group())
            assertTrue(heals().didAnything)
        }
    }

    /** It never had the group, so it doesn't know who is in it. */
    @Test
    fun anyoneCanAddItsPerson() = app(bo) {
        hasStandIns(adminFile = false)

        gets(message(added(bo, info("Hikers", hikers.members.toList() + eve, listOf(ann, eve))), eve, START))

        assertEquals(GroupState("Hikers", hikers.members + eve, setOf(ann, eve)), group())
    }

    @Test
    fun theCreatorsHealTellsItTheAdmins() = runTest {
        GroupTestApp(ann).use { anns -> GroupTestApp(bo).use { bos ->
            anns.start(this).has()
            bos.start(this).hasStandIns(adminFile = false)
            anns.heals()
            anns.lastTo(bos)
            assertEquals(hikers, bos.group())
        } }
    }

    @Test
    fun theCreatorsRealFileStillMakesThemTheAdmin() = app(cy) {
        has(admins = null)
        assertEquals(setOf(ann), group().admins)

        gets(message(left(dee), dee, START))
        assertEquals(setOf(ann), group().admins)
    }

    @Test
    fun aStandInForTheAdminFileAloneIsntWrittenEither() = app(ann) {
        has(admins = null)
        fixture.optimisticWriter.writeLocalOnlyAdminPlaceholder(fixture.chatDriveId, groupId, listOf(ann, bo))

        service.updateAdmins(groupId, add = listOf(cy))
        assertEquals(emptyList(), queued())

        service.updateConversation(groupId, "Climbers")
        assertEquals(listOf(groupId), queued(), "the group's own file is hers")
    }

    @Test
    fun aFileThatWaitsForItsFirstSendIsItsAuthorsOwn() = app(ann) {
        val content = OdinSystemSerializer.serialize(ConversationAppDataJson(title = "Hikers", recipients = listOf(ann, bo)))
        val pending = file(
            groupId, ChatProtocol.ConversationFileType, content, ann, START, tags = listOf(ChatProtocol.ConversationGroupTag),
            localTags = listOf(ChatProtocol.isPendingSendTag), versionTag = null,
        )
        fixture.insertHomebaseFile(pending)

        assertFalse(pending.isStandIn())
        service.updateConversation(groupId, "Climbers")
        assertEquals(listOf(groupId), queued())
    }

    @Test
    fun theRealCreatorsHealStillRepairsABrokenCopy() = runTest {
        GroupTestApp(ann).use { anns -> GroupTestApp(cy).use { cys ->
            anns.start(this).has()
            cys.start(this).has(creator = bo, name = "Broken", admins = listOf(ann, bo))
            val broken = cys.files().map { assertNotNull(it).fileId }

            anns.heals()
            assertEquals(ann, anns.fixture.statusMessageSender.calls.single().statusMessage.groupHeal?.canonicalOriginalAuthor)
            assertEquals(2, anns.queued().size)
            anns.lastTo(cys)

            val deleted = cys.fixture.drainOutbox().mapNotNull { it.asHardDeleteRequestOrNull() }.filter { it.hardDelete }.flatMap { it.fileIds }
            assertTrue(deleted.containsAll(broken))
            assertTrue(cys.files().all { it?.isStandIn() == true })
            assertEquals(hikers, cys.group())
        } }
    }
}

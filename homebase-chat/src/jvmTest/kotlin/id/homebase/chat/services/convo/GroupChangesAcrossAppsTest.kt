package id.homebase.chat.services.convo

import id.homebase.api.chat.GroupState
import id.homebase.api.chat.groupAdminFileUniqueId
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.ConversationState
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.GroupHealInfo
import id.homebase.chat.services.StatusMessage
import id.homebase.chat.services.StatusMessageData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable

class GroupChangesAcrossAppsTest {

    private suspend fun withApps(scope: TestScope, people: List<OdinId>, block: suspend (Map<OdinId, GroupTestApp>) -> Unit) {
        val apps = people.associateWith { GroupTestApp(it).start(scope).has() }
        try {
            block(apps)
        } finally {
            apps.values.forEach { it.close() }
        }
    }

    /** What [app] just sent, as the others' servers hand it over. */
    private fun sentBy(app: GroupTestApp): List<HomebaseFile> = app.fixture.statusMessageSender.calls.map {
        message(it.statusMessage, app.me, assertNotNull(it.userDate).milliseconds)
    }.also { app.fixture.statusMessageSender.calls.clear() }

    private fun <T> List<T>.permutations(): Sequence<List<T>> =
        if (size <= 1) sequenceOf(this) else indices.asSequence().flatMap { i -> (take(i) + drop(i + 1)).permutations().map { listOf(this[i]) + it } }

    @Test
    fun everyoneEndsWithTheSameGroupWhateverOrderTheMessagesCome() = runTest {
        lateinit var messages: List<HomebaseFile>
        withApps(this, listOf(ann, bo)) { apps ->
            val anns = apps.getValue(ann)
            val bos = apps.getValue(bo)
            bos.service.updateAdmins(groupId, add = listOf(cy))
            bos.service.removeGroupMember(groupId, dee)
            anns.service.updateConversation(groupId, "Climbers")
            anns.service.leaveGroup(groupId)
            bos.service.updateGroupMembers(groupId, add = listOf(eve))
            messages = sentBy(bos) + sentBy(anns)
        }
        assertEquals(5, messages.size)
        val expected = GroupState("Climbers", setOf(bo, cy, eve), setOf(bo, cy))

        withApps(this, listOf(cy, dee)) { apps ->
            for (app in apps.values) {
                app.gets(*messages.toTypedArray())
                assertEquals(expected, app.group(), "all at once")
            }
        }
        for (order in messages.permutations()) app(cy) {
            has()
            for (message in order) gets(message)
            // Some come twice, and late.
            gets(order.first(), order[2])
            assertEquals(expected, group(), order.joinToString { it.fileMetadata.appData.content!! })
        }
    }

    @Test
    fun twoAdminsLeavingAtOnceGivesEveryoneTheSameNewAdmin() = runTest {
        lateinit var messages: List<HomebaseFile>
        withApps(this, listOf(ann, bo)) { apps ->
            apps.values.forEach { it.service.leaveGroup(groupId) }
            messages = apps.values.flatMap { sentBy(it) }
        }

        for (me in listOf(cy, dee)) for (order in messages.permutations()) app(me) {
            // Their lists needn't be in the same order.
            has(members = if (me == cy) listOf(dee, bo, cy, ann) else listOf(ann, cy, dee, bo))
            for (message in order) gets(message)
            assertEquals(GroupState("Hikers", setOf(cy, dee), setOf(cy)), group())
        }
    }

    /** Split before the date: each has another name and other members, and only what the files say. */
    @Test
    fun healFromAnAdminWhoIsntTheCreatorRepairsASplitGroup() = runTest {
        withApps(this, listOf(ann, bo, cy)) { apps ->
            apps.getValue(ann).has(members = listOf(ann, bo, cy, dee, eve), updated = START + 1)
            apps.getValue(bo).has(members = listOf(ann, bo, cy), name = "Climbers", updated = START + 1)
            val bos = apps.getValue(bo)

            bos.fixture.buildHealService(bos.service).healGroupDistribution(groupId)
            val heal = sentBy(bos)
            for (other in listOf(ann, cy)) apps.getValue(other).gets(*heal.toTypedArray())

            val healthy = GroupState("Climbers", setOf(ann, bo, cy), setOf(ann, bo))
            for (app in apps.values) assertEquals(healthy, app.group(), "${app.me}")
        }
    }

    /** Bo loses the role while he's offline, and renames the group meanwhile: not everyone hears the two in the same order. */
    @Test
    fun whatSomeoneDidNotKnowingTheyLostTheRoleDiffersUntilAHeal() = runTest {
        withApps(this, listOf(ann, bo, cy, dee)) { apps ->
            val (anns, bos, cys, dees) = listOf(ann, bo, cy, dee).map(apps::getValue)
            anns.service.updateAdmins(groupId, remove = listOf(bo))
            bos.service.updateConversation(groupId, "Climbers")
            val lost = sentBy(anns).single()
            val renamed = sentBy(bos).single()

            for ((app, heard) in mapOf(anns to listOf(renamed), bos to listOf(lost), cys to listOf(renamed, lost), dees to listOf(lost, renamed))) {
                heard.forEach { app.gets(it) }
            }
            assertEquals(listOf("Hikers", "Climbers", "Climbers", "Hikers"), listOf(anns, bos, cys, dees).map { it.group().name })
            assertEquals(setOf(setOf(ann)), apps.values.map { it.group().admins }.toSet())

            anns.fixture.buildHealService(anns.service).healGroupDistribution(groupId)
            val heal = sentBy(anns).single()
            for (app in listOf(bos, cys, dees)) app.gets(heal)
            assertEquals(setOf(anns.group()), apps.values.map { it.group() }.toSet())
        }
    }

    @Test
    fun aBatchGoesOutInOneChainAMillisecondApart() = app(bo) {
        has()

        service.updateGroupMembers(groupId, remove = listOf(cy, dee))

        val (first, second) = fixture.statusMessageSender.calls
        assertEquals(1, assertNotNull(second.userDate).milliseconds - assertNotNull(first.userDate).milliseconds)
        assertEquals(first.messageUniqueId, second.previousMessageUniqueId)
    }

    @Test
    fun ofABatchThatFailsHalfwayWhatWasSentCounts() = app(bo) {
        has()
        fixture.statusMessageSender.failWith = IllegalStateException("not sent")
        fixture.statusMessageSender.failAfter = 1

        assertFailsWith<IllegalStateException> { service.updateGroupMembers(groupId, remove = listOf(cy, dee)) }

        assertEquals(setOf(ann, bo, dee), group().members)
        assertEquals(listOf(groupId), fixture.conversationLoader.loaded, "and is shown")
    }

    @Test
    fun whoeverMadeAChangeSeesWhatTheOthersDo() = runTest {
        withApps(this, listOf(bo, cy)) { apps ->
            val bos = apps.getValue(bo)
            val cys = apps.getValue(cy)
            suspend fun check(what: String, change: suspend (ConversationService) -> Unit) {
                change(bos.service)
                cys.gets(*sentBy(bos).toTypedArray())
                assertEquals(bos.group(), cys.group(), what)
            }
            check("renamed") { it.updateConversation(groupId, "Climbers") }
            check("removed") { it.removeGroupMember(groupId, ann) }
            check("added back") { it.updateGroupMembers(groupId, add = listOf(ann)) }
            assertEquals(setOf(bo), cys.group().admins, "Ann is back as a member")
            check("promoted") { it.updateAdmins(groupId, add = listOf(cy)) }
            check("demoted") { it.updateAdmins(groupId, remove = listOf(cy)) }
            check("promoted again") { it.updateAdmins(groupId, add = listOf(cy)) }
            bos.service.leaveGroup(groupId)
            cys.gets(*sentBy(bos).toTypedArray())
            assertEquals(ConversationState.Left, bos.state())
            assertEquals(GroupState("Climbers", setOf(ann, cy, dee), setOf(cy)), cys.group())
        }
    }

    @Test
    fun theCreatorsNewPhotoStillArrivesAfterAnotherAdminsRename() {
        for (me in listOf(cy, bo)) app(me) {
            has()
            val file = assertNotNull(file(groupId))
            if (me == bo) service.updateConversation(groupId, "Climbers") else gets(message(renamed("Climbers"), bo, START))

            assertEquals(file, file(groupId), "our copy is as the creator's app left it, so our server takes the next one")
            assertNull(fixture.dbm.outbox.selectByDriveAndUnique(fixture.chatDriveId, groupId))

            val photo = PayloadDescriptor(key = ChatProtocol.ConversationImageKey, contentType = "image/jpeg", iv = Base64Bytes(ByteArray(16)))
            has(updated = START + 5, payloads = listOf(photo))
            val shown = service.requireConversation(groupId)
            assertEquals("Climbers", shown.name)
            assertNotNull(shown.avatarModel.imageData)
        }
    }

    @Test
    fun onlyAnAddWritesTheCreatorsFiles() = app(bo) {
        has()
        val adminFileId = groupAdminFileUniqueId(groupId)
        val adminFile = file(adminFileId)
        suspend fun queued() = listOf(groupId, adminFileId).filter { fixture.dbm.outbox.selectByDriveAndUnique(fixture.chatDriveId, it) != null }

        service.updateAdmins(groupId, add = listOf(cy))
        service.updateAdmins(groupId, remove = listOf(cy))
        service.removeGroupMember(groupId, ann)
        service.removeGroupMember(groupId, dee)
        assertEquals(emptyList(), queued())

        service.updateGroupMembers(groupId, add = listOf(eve))
        assertEquals(listOf(groupId), queued(), "today's app gets the group from it")
        fixture.drainOutbox()
        fixture.dbm.outbox.deleteBy(fixture.chatDriveId, groupId)

        service.updateAdmins(groupId, add = listOf(cy))
        service.leaveGroup(groupId)
        assertEquals(emptyList(), queued())
        assertEquals(adminFile, file(adminFileId))

        val wasAdmin = fixture.statusMessageSender.calls.filter { it.statusMessage.subjectWasAdmin != null }
        assertEquals(listOf(StatusMessage.ConversationMemberRemoved to ann), wasAdmin.map { it.statusMessage.statusMessage to it.statusMessage.subject })
    }

    @Test
    fun aLeaveNobodyIsToldOfDoesntHappen() = app(bo) {
        has()
        fixture.statusMessageSender.failWith = IllegalStateException("not sent")

        assertFailsWith<IllegalStateException> { service.leaveGroup(groupId) }

        assertEquals(ConversationState.Active, state())
    }

    /** The file they take our leave from is ours. */
    @Test
    fun theCreatorLeavesAlsoWhenNobodyIsToldOfIt() = app(ann) {
        has()
        fixture.buildHealService(service).healGroupDistribution(groupId)
        fixture.statusMessageSender.failWith = IllegalStateException("not sent")

        service.leaveGroup(groupId)

        assertEquals(ConversationState.Left, state())
    }

    @Test
    fun aClockThatRunsBehindDoesntLoseItsOwnChange() = app(bo) {
        has()
        val ahead = UnixTimeUtc.now().milliseconds + 60_000
        gets(message(renamed("From a clock ahead"), ann, ahead))

        service.updateConversation(groupId, "Mine, after that")

        assertEquals("Mine, after that", group().name)
    }

    /** [StatusMessageData] as the app before this has it. */
    @Serializable
    private class TodaysStatus(val statusMessage: StatusMessage, val subject: OdinId? = null, val groupHeal: GroupHealInfo? = null)

    @Test
    fun todaysAppReadsTheNewMessages() = app(bo) {
        has()
        service.updateConversation(groupId, "Climbers")
        service.updateGroupMembers(groupId, add = listOf(eve))
        service.removeGroupMember(groupId, ann)

        val read = fixture.statusMessageSender.calls.map {
            OdinSystemSerializer.deserialize<TodaysStatus>(OdinSystemSerializer.serialize(it.statusMessage))
        }

        assertEquals(
            listOf(
                StatusMessage.ConversationTitleUpdated to null,
                StatusMessage.ConversationMemberAdded to eve,
                StatusMessage.ConversationMemberRemoved to ann,
            ),
            read.map { it.statusMessage to it.subject },
        )
    }
}

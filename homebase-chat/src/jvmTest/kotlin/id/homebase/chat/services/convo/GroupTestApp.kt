package id.homebase.chat.services.convo

import id.homebase.api.chat.GroupState
import id.homebase.api.chat.groupAdminFileUniqueId
import id.homebase.api.chat.groupChangesUniqueId
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.LocalAppMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.AesCbc
import id.homebase.api.sync.database.Outbox
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.GroupHealInfo
import id.homebase.chat.services.StatusMessage
import id.homebase.chat.services.StatusMessageData
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable

internal const val DAY_MS = 24L * 60 * 60 * 1000
internal const val START = ChatProtocol.GroupChangesCountFromMs + DAY_MS

internal val ann = OdinId("ann.test")
internal val bo = OdinId("bo.test")
internal val cy = OdinId("cy.test")
internal val dee = OdinId("dee.test")
internal val eve = OdinId("eve.test")
internal val groupId = Uuid.parse("11111111-2222-3333-4444-555555555555")

/** One person's app: its own database, and the server's side of the files played by the test. */
internal class GroupTestApp(val me: OdinId) : AutoCloseable {
    val fixture = ConversationServiceTestFixture(me.domainName)
    lateinit var service: ConversationService
    val changes get() = fixture.groupChanges

    suspend fun start(scope: TestScope) = apply { service = fixture.build(scope) }

    suspend fun file(uniqueId: Uuid) = fixture.getConversationFile(uniqueId)

    /** The ones of [uniqueIds] that wait to be sent; the group's own two files unless named. */
    suspend fun queued(uniqueIds: List<Uuid>? = null): List<Uuid> = (uniqueIds ?: listOf(groupId, groupAdminFileUniqueId(groupId)))
        .filter { fixture.dbm.outbox.selectByDriveAndUnique(fixture.chatDriveId, it) != null }

    suspend fun changesFile() = file(groupChangesUniqueId(groupId))

    suspend fun has(
        id: Uuid = groupId,
        members: List<OdinId> = listOf(ann, bo, cy, dee),
        admins: List<OdinId>? = listOf(ann, bo),
        name: String = "Hikers",
        creator: OdinId = ann,
        updated: Long = START,
        localTags: List<Uuid> = emptyList(),
        payloads: List<PayloadDescriptor>? = null,
    ) = apply {
        val content = ConversationAppDataJson(title = name, recipients = members)
        fixture.insertHomebaseFile(
            file(id, ChatProtocol.ConversationFileType, OdinSystemSerializer.serialize(content), creator, updated,
                tags = listOf(ChatProtocol.ConversationGroupTag), localTags = localTags, payloads = payloads),
        )
        if (admins != null) {
            fixture.insertHomebaseFile(
                file(groupAdminFileUniqueId(id), ChatProtocol.ConversationAdminFileType,
                    OdinSystemSerializer.serialize(ConversationAdminInfo(admins)), creator, updated, groupId = id),
            )
        }
    }

    suspend fun group(id: Uuid = groupId): GroupState = service.requireConversation(id).let { GroupState(it.name, it.participants.toSet(), it.admins) }

    suspend fun state() = service.requireConversation(groupId).conversationState

    /** Live, in one batch: they're in the chat before the app hears of them. */
    suspend fun gets(vararg messages: HomebaseFile): Set<Uuid> {
        messages.forEach { fixture.insertHomebaseFile(it) }
        return changes.receive(messages.toList())
    }

    /** With a sync, which says nothing about what it brought. */
    suspend fun syncs(vararg messages: HomebaseFile, isAll: Boolean = true): Set<Uuid> {
        messages.forEach { fixture.insertHomebaseFile(it) }
        return changes.takeInSynced(isAll)
    }

    override fun close() = fixture.close()
}

internal fun file(
    uniqueId: Uuid,
    fileType: Int,
    content: String?,
    sender: OdinId?,
    updated: Long,
    dataType: Int = 0,
    groupId: Uuid? = null,
    userDate: Long? = null,
    tags: List<Uuid>? = null,
    localTags: List<Uuid> = emptyList(),
    originalAuthor: OdinId? = sender,
    versionTag: Uuid? = Uuid.random(),
    keyHeader: KeyHeader = KeyHeader.newRandom16(),
    payloads: List<PayloadDescriptor>? = null,
    fileState: FileState = FileState.Active,
    created: Long = updated,
) = HomebaseFile(
    fileId = Uuid.random(),
    driveId = Uuid.parse("9ff813af-f2d6-1e2f-9b9d-b189e72d1a11"),
    serverFileIsEncrypted = true,
    fileState = fileState,
    fileSystemType = FileSystemType.Standard,
    keyHeader = keyHeader,
    fileMetadata = FileMetadata(
        appData = AppFileMetaData(
            uniqueId = uniqueId, tags = tags, fileType = fileType, dataType = dataType, groupId = groupId, userDate = userDate, content = content,
        ),
        localAppData = LocalAppMetadata(tags = localTags),
        created = UnixTimeUtc(created),
        updated = UnixTimeUtc(updated),
        senderOdinId = sender,
        originalAuthor = originalAuthor,
        versionTag = versionTag,
        payloads = payloads,
    ),
    serverMetadata = ServerMetadata(
        accessControlList = AccessControlList(requiredSecurityGroup = "owner"),
        allowDistribution = false,
        fileSystemType = FileSystemType.Standard,
        fileByteCount = 100,
        originalRecipientCount = 0,
    ),
    priority = 100,
    fileByteCount = 100,
)

internal fun conversationFile(
    id: Uuid,
    at: Long,
    localTags: List<Uuid> = emptyList(),
    owner: OdinId = OdinId("owner.test"),
    others: List<OdinId> = listOf(OdinId("alice.test")),
    content: String = OdinSystemSerializer.serialize(ConversationAppDataJson(title = "", recipients = others + owner)),
) = file(id, ChatProtocol.ConversationFileType, content, sender = owner, updated = at, localTags = localTags)

/** [sender] is what our own server says; [originalAuthor] what the sending one does. */
internal fun message(
    status: StatusMessageData,
    sender: OdinId?,
    at: Long,
    conversationId: Uuid = groupId,
    originalAuthor: OdinId? = sender,
    localTags: List<Uuid> = emptyList(),
) = file(
    Uuid.random(), ChatProtocol.MessageFileType, OdinSystemSerializer.serialize(status), sender, at,
    dataType = ChatProtocol.ChatStatusMessageDataType, groupId = conversationId, userDate = at,
    originalAuthor = originalAuthor, localTags = localTags,
)

internal fun renamed(name: String?) = StatusMessageData(StatusMessage.ConversationTitleUpdated, title = name)
internal fun added(who: OdinId, group: GroupHealInfo? = null) = StatusMessageData(StatusMessage.ConversationMemberAdded, who, groupHeal = group)
internal fun removed(who: OdinId, wasAdmin: Boolean? = null) =
    StatusMessageData(StatusMessage.ConversationMemberRemoved, who, subjectWasAdmin = wasAdmin)
internal fun left(who: OdinId) = StatusMessageData(StatusMessage.ConversationMemberLeft, who)
internal fun promoted(who: OdinId) = StatusMessageData(StatusMessage.ConversationAdminAdded, who)
internal fun demoted(who: OdinId) = StatusMessageData(StatusMessage.ConversationAdminRemoved, who)

internal fun info(name: String, members: List<OdinId>, admins: List<OdinId>?, of: Uuid = groupId, creator: OdinId = ann) = GroupHealInfo(
    conversationUniqueId = of, canonicalOriginalAuthor = creator, canonicalVersionTag = null, canonicalTitle = name,
    canonicalParticipants = members, canonicalAdminFileUniqueId = Uuid.random(), canonicalAdminVersionTag = null, canonicalAdmins = admins,
)

internal fun healed(info: GroupHealInfo) = StatusMessageData(StatusMessage.GroupHealRequested, groupHeal = info)

/** [StatusMessageData] as the app before this has it. */
@Serializable
internal class TodaysStatus(val statusMessage: StatusMessage, val subject: OdinId? = null, val groupHeal: TodaysGroup? = null)

@Serializable
internal class TodaysGroup(val conversationUniqueId: Uuid, val canonicalOriginalAuthor: OdinId, val canonicalParticipants: List<OdinId>)

/** The person's own server, for the one file their devices share. */
internal class OwnServer {
    var stored: HomebaseFile? = null
    var refused = 0

    /** Sends what [app] has queued of it, as the outbox would. */
    suspend fun takesFrom(app: GroupTestApp) {
        takes(app, sending(app) ?: return)
    }

    /** What [app] has on its way: until it's here, the app can replace the row. */
    suspend fun sending(app: GroupTestApp): Outbox? =
        app.fixture.dbm.outbox.selectByDriveAndUnique(app.fixture.chatDriveId, groupChangesUniqueId(groupId))

    suspend fun takes(app: GroupTestApp, row: Outbox) {
        app.fixture.dbm.outbox.deleteByRowId(row.rowId)
        if (row.uploadType == DriveOutboxUploader.UploadNewFile) {
            val request = row.asUploadFileRequest()
            assertTrue(request.existingFileIsSuccess)
            assertEquals(null, request.transitOptions?.recipients?.takeIf { it.isNotEmpty() })
            if (stored == null) store(request.metadata, request.keyHeader) else refused++
        } else {
            val request = row.asUpdateFileRequestOrNull()!!
            assertEquals(emptyList(), request.instructions.recipients)
            if (request.metadata.versionTag == stored?.fileMetadata?.versionTag) store(request.metadata, request.keyHeader!!) else refused++
        }
    }

    private suspend fun store(metadata: UploadFileMetadata, keyHeader: KeyHeader) {
        val plain = AesCbc.decrypt(Base64.decode(metadata.appData.content!!), keyHeader.aesKey, keyHeader.iv).decodeToString()
        stored = file(
            metadata.appData.uniqueId!!, metadata.appData.fileType!!, plain, sender = null,
            updated = (stored?.fileMetadata?.updated?.milliseconds ?: START) + 1, tags = metadata.appData.tags, keyHeader = keyHeader,
        )
    }

    suspend fun syncsTo(app: GroupTestApp) {
        app.fixture.insertHomebaseFile(stored ?: return)
        app.changes.settle(setOf(groupId))
    }
}

internal fun app(me: OdinId, block: suspend GroupTestApp.(TestScope) -> Unit) = runTest { GroupTestApp(me).use { it.start(this).block(this) } }

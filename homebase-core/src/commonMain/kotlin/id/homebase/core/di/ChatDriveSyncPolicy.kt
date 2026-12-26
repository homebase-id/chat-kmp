package id.homebase.core.di

import id.homebase.api.chat.GROUP_CHANGES_FILE_TYPE
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.sync.DriveSyncPolicy
import id.homebase.chat.services.ChatProtocol
import id.homebase.core.sync.RegistryDriveFileType
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid

private val groupFiles =
    FileQueryParams(fileType = listOf(ChatProtocol.ConversationAdminFileType, GROUP_CHANGES_FILE_TYPE))

/**
 * A fresh sync pulls the last 14 days of chat plus, whatever their age, the files [DriveSyncPolicy.initialQueries] names;
 * older messages come per conversation, through ChatMessageStream.loadOlderMessagesFromServer.
 */
internal val chatDriveSyncPolicy = DriveSyncPolicy(
    fullSyncWindow = 14.days,
    initialQueries = listOf(
        FileQueryParams(fileType = listOf(ChatProtocol.ConversationFileType)),
        groupFiles,
        FileQueryParams(fileType = listOf(RegistryDriveFileType)),
    ),
    catchUp = DriveSyncPolicy.CatchUp(
        doneKey = Uuid.parse("00000000-0000-0000-0000-0000000b0103"),
        queries = listOf(groupFiles),
    ),
)

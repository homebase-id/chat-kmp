package id.homebase.core.di

import id.homebase.api.chat.GROUP_CHANGES_FILE_TYPE
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.DriveSyncPolicy
import id.homebase.chat.services.ChatFilledFrom
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.convo.newestReadArrival
import id.homebase.core.sync.RegistryDriveFileType
import id.homebase.core.util.isWeb
import kotlin.uuid.Uuid

/** The web app's database is in memory: it starts with nothing at every page load. */
internal val deviceKeepsMessages: Boolean get() = !isWeb()

/**
 * A fresh sync of the chat drive: what the conversation list is made of, then the newest 1,000 messages; or, when the device
 * doesn't keep them, only those since anything was last read. Older ones come per chat, through
 * [id.homebase.chat.services.ChatMessageStream.loadOlderMessagesFromServer].
 */
internal fun chatDriveSyncPolicy(keepsMessages: Boolean) = DriveSyncPolicy(
    freshStart = DriveSyncPolicy.FreshStart(
        first = FileQueryParams(
            fileType = listOf(
                ChatProtocol.ConversationFileType,
                ChatProtocol.ConversationAdminFileType,
                GROUP_CHANGES_FILE_TYPE,
                RegistryDriveFileType,
            ),
        ),
        startingPoint = ::newestReadArrival,
        stopsAtStartingPoint = !keepsMessages,
        neverLeftOut = FileQueryParams(
            fileType = listOf(ChatProtocol.MessageFileType),
            dataType = listOf(ChatProtocol.ChatStatusMessageDataType),
        ),
        neverLeftOutSince = UnixTimeUtc(ChatProtocol.GroupChangesCountFromMs),
        onNewestWritten = ChatFilledFrom::startOver,
    ),
    catchUp = DriveSyncPolicy.CatchUp(
        doneKey = Uuid.parse("00000000-0000-0000-0000-0000000b0103"),
        queries = listOf(FileQueryParams(fileType = listOf(ChatProtocol.ConversationAdminFileType, GROUP_CHANGES_FILE_TYPE))),
    ),
)

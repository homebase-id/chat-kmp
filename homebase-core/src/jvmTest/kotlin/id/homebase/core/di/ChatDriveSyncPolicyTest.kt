package id.homebase.core.di

import id.homebase.chat.services.ChatProtocol
import kotlin.test.Test
import kotlin.test.assertEquals

class ChatDriveSyncPolicyTest {

    @Test
    fun allAdminAndGroupChangesFilesLoadRightAfterTheConversations() {
        val fileTypes = chatDriveSyncPolicy.initialQueries.map { it.fileType }

        assertEquals(listOf(ChatProtocol.ConversationFileType), fileTypes[0])
        assertEquals(listOf(ChatProtocol.ConversationAdminFileType, ChatProtocol.GroupChangesFileType), fileTypes[1])
    }

    @Test
    fun anInstallFromBeforeTheQueryCatchesUpOnIt() =
        assertEquals(listOf(chatDriveSyncPolicy.initialQueries[1]), chatDriveSyncPolicy.catchUp?.queries)
}

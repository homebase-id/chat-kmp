package id.homebase.core.di

import id.homebase.api.chat.GROUP_CHANGES_FILE_TYPE
import id.homebase.chat.services.ChatProtocol
import id.homebase.core.sync.RegistryDriveFileType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChatDriveSyncPolicyTest {

    @Test
    fun theListsFilesComeInOneRequest() = assertEquals(
        setOf(ChatProtocol.ConversationFileType, ChatProtocol.ConversationAdminFileType, GROUP_CHANGES_FILE_TYPE, RegistryDriveFileType),
        assertNotNull(chatDriveSyncPolicy(keepsMessages = true).freshStart).first.fileType?.toSet(),
    )

    @Test
    fun onlyADeviceThatKeepsNothingStopsAtWhatWasRead() {
        assertFalse(chatDriveSyncPolicy(keepsMessages = true).freshStart!!.stopsAtStartingPoint)
        assertTrue(chatDriveSyncPolicy(keepsMessages = false).freshStart!!.stopsAtStartingPoint)
        assertTrue(databaseIsKept, "the desktop app has a database")
    }

    @Test
    fun statusMessagesAreNeverLeftOut() {
        val start = chatDriveSyncPolicy(keepsMessages = false).freshStart!!
        assertEquals(listOf(ChatProtocol.ChatStatusMessageDataType), start.neverLeftOut.dataType)
        assertEquals(ChatProtocol.GroupChangesCountFromMs, start.neverLeftOutSince.milliseconds)
    }

    @Test
    fun anInstallFromBeforeTheGroupFilesCatchesUpOnThem() = assertEquals(
        listOf(listOf(ChatProtocol.ConversationAdminFileType, GROUP_CHANGES_FILE_TYPE)),
        chatDriveSyncPolicy(keepsMessages = true).catchUp?.queries?.map { it.fileType },
    )
}

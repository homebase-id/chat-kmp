package id.homebase.chat.groupsettings

import id.homebase.api.common.OdinId
import id.homebase.core.contacts.ContactConnectionState
import id.homebase.core.contacts.ContactUiModel
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GroupSettingsUiStateTest {

    @Test
    fun healIsThereForEveryAdminNotOnlyTheCreator() {
        assertTrue(GroupSettingsUiState(isCurrentUserGroupAdmin = true).canHeal)
        assertFalse(GroupSettingsUiState(isCurrentUserGroupAdmin = false).canHeal)
        assertFalse(GroupSettingsUiState(isCurrentUserGroupAdmin = true, isLegacyGroup = true).canHeal)
    }

    @Test
    fun itWaitsForTheChecksOfWhatTheOthersHave() {
        val checking = mapOf(OdinId("sam.test") to MemberFileExistsStatus.Loading)

        assertFalse(GroupSettingsUiState(isCurrentUserGroupAdmin = true, mainFileExists = checking).canHeal)
    }

    @Test
    fun onlySomeoneWhoJustConnectedIsCheckedAgain() {
        val sam = ContactUiModel.fallbackFor(OdinId("sam.test"))
        val connected = sam.copy(connectionState = ContactConnectionState.Connected)

        assertTrue(GroupSettingsUiState(contacts = listOf(connected)).someoneConnectedSince(listOf(sam)))
        assertFalse(GroupSettingsUiState(contacts = listOf(connected)).someoneConnectedSince(listOf(connected)))
        assertFalse(GroupSettingsUiState(contacts = listOf(connected)).someoneConnectedSince(emptyList()))
        assertFalse(GroupSettingsUiState(contacts = listOf(sam)).someoneConnectedSince(listOf(sam)))
    }
}

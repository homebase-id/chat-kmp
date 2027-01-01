package id.homebase.chat.groupsettings

import id.homebase.api.client.connections.IntroductionPreflightStatus
import id.homebase.api.common.OdinId
import id.homebase.core.contacts.ContactConnectionState
import id.homebase.core.contacts.ContactUiModel
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun onlySomeoneWhoJustConnectedLosesTheirOldCheck() {
        val sam = ContactUiModel.fallbackFor(OdinId("sam.test"))
        val kim = ContactUiModel.fallbackFor(OdinId("kim.test")).copy(connectionState = ContactConnectionState.Connected)
        val state = GroupSettingsUiState(
            contacts = listOf(sam, kim),
            introductionPreflight = mapOf(
                sam.odinId to IntroductionPreflightStatus.NotConnected,
                kim.odinId to IntroductionPreflightStatus.RecipientTimedOut,
            ),
        )

        assertEquals(state, state.withContacts(listOf(sam, kim)))
        val after = state.withContacts(listOf(sam.copy(connectionState = ContactConnectionState.Connected), kim))
        assertEquals(mapOf(kim.odinId to IntroductionPreflightStatus.RecipientTimedOut), after.introductionPreflight)
    }
}

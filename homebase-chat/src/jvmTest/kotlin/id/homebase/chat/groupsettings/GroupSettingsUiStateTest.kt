package id.homebase.chat.groupsettings

import id.homebase.api.common.OdinId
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
}

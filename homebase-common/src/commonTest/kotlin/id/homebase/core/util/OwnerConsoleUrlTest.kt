package id.homebase.core.util

import id.homebase.api.common.OdinId
import kotlin.test.Test
import kotlin.test.assertEquals

class OwnerConsoleUrlTest {
    @Test
    fun everyPageOpensOnTheIdentitysOwnConsole() {
        val frodo = OdinId("frodo.dotyou.cloud")
        val expected = mapOf(
            OwnerConsolePage.SecurityOverview to "https://frodo.dotyou.cloud/owner/security/overview",
            OwnerConsolePage.ChangePassword to "https://frodo.dotyou.cloud/owner/security/change-password",
            OwnerConsolePage.PasswordRecovery to "https://frodo.dotyou.cloud/owner/security/password-recovery",
            OwnerConsolePage.ReleaseShards to "https://frodo.dotyou.cloud/owner/security/release-shards",
            OwnerConsolePage.LogInAgain to "https://frodo.dotyou.cloud/owner/login?redeal=1&returnUrl=%2Fowner%2Fsecurity%2Foverview",
            OwnerConsolePage.Dns to "https://frodo.dotyou.cloud/owner/security/dns",
            OwnerConsolePage.Email to "https://frodo.dotyou.cloud/owner/security/email",
            OwnerConsolePage.DeleteAccount to "https://frodo.dotyou.cloud/owner/settings/delete",
        )
        assertEquals(expected, OwnerConsolePage.entries.associateWith { frodo.ownerConsoleUrl(it) })
    }
}

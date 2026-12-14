package id.homebase.core.ui.screens.feed

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.core.settings.ThemeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArticleWebThemeTest {
    @Test
    fun explicitThemeWinsOverSystem() {
        assertEquals(true, resolveIsDark(ThemeState.Dark, isSystemDark = false))
        assertEquals(false, resolveIsDark(ThemeState.Light, isSystemDark = true))
    }

    @Test
    fun systemThemeFollowsSystem() {
        assertEquals(true, resolveIsDark(ThemeState.System, isSystemDark = true))
        assertEquals(false, resolveIsDark(ThemeState.System, isSystemDark = false))
    }

    @Test
    fun injectionScriptCarriesTheTheme() {
        val credentials = ApiCredentials.create(OdinId("frodo.dotyou.cloud"), "t", SecureByteArray(ByteArray(16)))
        assertTrue("'prefersDark', '1'" in buildFeedInjectionScript(credentials, isDark = true))
        assertTrue("'prefersDark', '0'" in buildFeedInjectionScript(credentials, isDark = false))
    }
}

package id.homebase.core.ui.screens.security

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.core.security.SecurityHint
import id.homebase.core.security.SecurityHints
import id.homebase.core.security.SecurityPart
import id.homebase.core.test.saveCardShot
import id.homebase.core.test.setTestLocale
import id.homebase.core.ui.navigation.TopLevelNavIcon
import id.homebase.core.ui.navigation.TopLevelRoute
import id.homebase.core.ui.screens.account.AccountSettingsUi
import id.homebase.core.ui.screens.account.AccountSettingsUiState
import id.homebase.core.ui.screens.settings.SettingsActions
import id.homebase.core.ui.screens.settings.SettingsCategory
import id.homebase.core.ui.screens.settings.SettingsPaneRequest
import id.homebase.core.ui.screens.settings.SettingsPaneTarget
import id.homebase.core.ui.screens.settings.SettingsSidebar
import id.homebase.core.ui.screens.settings.SettingsUi
import id.homebase.core.ui.screens.settings.SettingsUiState
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SecurityMarksTest {

    private val mark = hasContentDescription("Needs attention")

    private fun hints(vararg hints: SecurityHint) = SecurityHints(FRODO, mapOf(SecurityPart.Recovery to hints.toSet()))

    private fun ComposeUiTest.shot(name: String) = saveCardShot("marks-$name")

    @Test
    fun theSidebarMarksTheCategoryWhereItIsFixed() {
        for ((hint, marked) in listOf(SecurityHint.PasswordOld to 1, SecurityHint.DnssecIncomplete to 1, SecurityHint.EmailBroken to 0)) {
            runDesktopComposeUiTest(width = 260, height = 700) {
                setTestLocale("en-US")
                setContent { HomebaseTheme(updatesSystemChrome = false) { SettingsSidebar(SettingsCategory.General, {}, hints = hints(hint)) } }
                waitForIdle()
                onAllNodes(mark, useUnmergedTree = true).assertCountEquals(marked)
                shot("sidebar-${hint.name}")
            }
        }
    }

    @Test
    fun theHubMarksTheRowWhereItIsFixed() = runDesktopComposeUiTest(width = 412, height = 900) {
        setTestLocale("en-US")
        val none = {}
        setContent {
            HomebaseTheme(updatesSystemChrome = false) {
                SettingsUi(SettingsUiState(), {}, SettingsActions(none, none, none, none, none, none, none, none, none, none, none, none, null), hints(SecurityHint.PasswordOld, SecurityHint.DomainBroken))
            }
        }
        waitForIdle()
        onAllNodes(mark, useUnmergedTree = true).assertCountEquals(2)
        for (row in listOf("securityButton", "accountButton")) onNode(mark and hasAnyAncestor(hasTestTag(row)), useUnmergedTree = true).assertExists()
        shot("hub")
    }

    @Test
    fun accountMarksYourDomain() = runDesktopComposeUiTest(width = 412, height = 900) {
        setTestLocale("en-US")
        setContent {
            HomebaseTheme(updatesSystemChrome = false) {
                AccountSettingsUi(AccountSettingsUiState(isLoading = false), {}, {}, {}, {}, {}, domainNeedsAttention = true)
            }
        }
        waitForIdle()
        onNode(mark and hasAnyAncestor(hasTestTag("yourDomainButton")), useUnmergedTree = true).assertExists()
        shot("account")
    }

    @Test
    fun emailsIconIsMarked() = runDesktopComposeUiTest(width = 120, height = 80) {
        setTestLocale("en-US")
        setContent { HomebaseTheme(updatesSystemChrome = false) { Column { TopLevelNavIcon(TopLevelRoute.Email, emailNeedsAttention = true) } } }
        waitForIdle()
        onNode(mark).assertExists()
        shot("email-icon")
    }

    @Test
    fun aLinkFromOutsideOpensThePaneAtItsPlace() {
        SettingsPaneRequest.openSecurity(helpOthers = true)
        assertEquals(SettingsPaneTarget(SettingsCategory.Security, helpOthers = true), SettingsPaneRequest.take())
        SettingsPaneRequest.openYourDomain()
        assertEquals(SettingsPaneTarget(SettingsCategory.Account, yourDomain = true), SettingsPaneRequest.take())
    }
}

package id.homebase.core.ui.screens.security

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.core.avatars.AppConnectionStatus
import id.homebase.core.avatars.OwnerAvatarState
import id.homebase.core.security.SecurityHint
import id.homebase.core.security.SecurityHints
import id.homebase.core.security.SecurityPart
import id.homebase.core.test.setTestLocale
import id.homebase.core.ui.navigation.RailOwnerAvatar
import id.homebase.core.ui.navigation.RailOwnerAvatarTag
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
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

@OptIn(ExperimentalTestApi::class)
class SecurityDotsTest {

    private val dot = hasContentDescription("Needs attention")

    private fun hints(vararg hints: SecurityHint) = SecurityHints(FRODO, mapOf(SecurityPart.Recovery to hints.toSet()))

    private fun ComposeUiTest.shot(name: String) {
        System.getenv("CARD_SHOTS_DIR")?.let { dir ->
            File(dir).mkdirs()
            ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File(dir, "dots-$name.png"))
        }
    }

    @Test
    fun theSidebarMarksTheCategoryWhereItIsFixed() {
        for ((hint, marked) in listOf(SecurityHint.PasswordOld to 1, SecurityHint.DnssecIncomplete to 1, SecurityHint.EmailBroken to 0)) {
            runDesktopComposeUiTest(width = 260, height = 700) {
                setTestLocale("en-US")
                setContent { HomebaseTheme(updatesSystemChrome = false) { SettingsSidebar(SettingsCategory.General, {}, hints = hints(hint)) } }
                waitForIdle()
                onAllNodes(dot, useUnmergedTree = true).assertCountEquals(marked)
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
        onAllNodes(dot, useUnmergedTree = true).assertCountEquals(2)
        for (row in listOf("securityButton", "accountButton")) onNode(dot and hasAnyAncestor(hasTestTag(row)), useUnmergedTree = true).assertExists()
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
        onNode(dot and hasAnyAncestor(hasTestTag("yourDomainButton")), useUnmergedTree = true).assertExists()
        shot("account")
    }

    @Test
    fun theAvatarAndEmailsIconAreMarked() = runDesktopComposeUiTest(width = 200, height = 120) {
        setTestLocale("en-US")
        val koin = koinApplication {
            modules(module {
                single { AvatarResolver(MutableStateFlow(emptyList())) }
                single<ImageLoader> { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
            })
        }
        val owner = OwnerSession(
            odinId = FRODO, displayName = "Frodo Baggins", firstName = "Frodo", surName = "Baggins",
            profileImageFileId = null, profileImageFileKey = null, profileImagePreviewThumbnail = null, status = null,
        )
        setContent {
            KoinIsolatedContext(koin) {
                HomebaseTheme(updatesSystemChrome = false) {
                    Row {
                        RailOwnerAvatar(owner, OwnerAvatarState(AppConnectionStatus.Connected, needsAttention = true), {})
                        Column { TopLevelNavIcon(TopLevelRoute.Email, emailNeedsAttention = true) }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(RailOwnerAvatarTag)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Connected, needs attention"))
        onNode(dot).assertExists()
        shot("avatar")
    }

    @Test
    fun aLinkFromOutsideOpensThePaneAtItsPlace() {
        SettingsPaneRequest.openSecurity(helpOthers = true)
        assertEquals(SettingsPaneTarget(SettingsCategory.Security, helpOthers = true), SettingsPaneRequest.take())
        SettingsPaneRequest.openYourDomain()
        assertEquals(SettingsPaneTarget(SettingsCategory.Account, yourDomain = true), SettingsPaneRequest.take())
    }
}

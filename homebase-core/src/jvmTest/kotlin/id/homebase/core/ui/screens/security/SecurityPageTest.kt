package id.homebase.core.ui.screens.security

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.security.RecoveryRisk
import id.homebase.api.client.security.RecoveryRiskLevel
import id.homebase.core.contacts.LocalPeopleNames
import id.homebase.core.contacts.PeopleNames
import id.homebase.core.security.Checked
import id.homebase.core.security.SecurityHint
import id.homebase.core.test.saveCardShot
import id.homebase.core.test.setTestLocale
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.util.FailureReason
import id.homebase.core.util.OwnerConsolePage
import kotlin.test.Test
import kotlin.test.assertEquals
import androidx.compose.runtime.CompositionLocalProvider
import org.koin.compose.KoinIsolatedContext

@OptIn(ExperimentalTestApi::class)
class SecurityPageTest {

    private val koin = avatarKoin()

    private val opened = mutableListOf<OwnerConsolePage>()
    private val actions = mutableListOf<SecurityUiAction>()

    private fun page(state: SecurityUiState, dark: Boolean = false, height: Int = 1500, helpOthers: Boolean = false, check: ComposeUiTest.() -> Unit) =
        runDesktopComposeUiTest(width = 412, height = height) {
            setTestLocale("en-US")
            setContent {
                KoinIsolatedContext(koin) {
                    HomebaseTheme(darkTheme = dark, updatesSystemChrome = false) {
                        CompositionLocalProvider(LocalPeopleNames provides PeopleNames(mapOf(SAM to "Sam Gamgee"))) {
                            SecurityUi(state, onAction = { actions += it }, onOpenPage = { opened += it }, onBackClick = {}, helpOthers = helpOthers)
                        }
                    }
                }
            }
            waitForIdle()
            check()
        }

    private fun ComposeUiTest.tap(tag: String) = onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

    private fun ComposeUiTest.shot(name: String) = saveCardShot("security-$name")

    private val troubled = healthySecurity.copy(
        recovery = Checked.Answer(
            healthyRecovery.copy(
                emailLastVerified = null,
                dealNeedsDealing = true,
                hasRecoveryKeyBeenViewed = false,
                recoveryRisk = RecoveryRisk(
                    isRecoverable = false,
                    healthLastChecked = daysAgo(0),
                    riskLevel = RecoveryRiskLevel.Critical,
                    players = healthyRecovery.recoveryRisk!!.players.map { it.copy(isConnected = false) },
                ),
            ),
        ),
        requests = Checked.Answer(listOf(samsRequest)),
    )

    @Test
    fun aHealthyPageShowsItsStatusesAndNoAttention() = page(healthySecurity) {
        shot("healthy")
        onNodeWithText("What needs attention").assertDoesNotExist()
        onAllNodesWithText("Last verified 3 days ago").fetchSemanticsNodes().let { assertEquals(2, it.size) }
        onNodeWithText("frodo@example.com\nVerified 3 days ago").assertExists()
        onNodeWithText("Recovery is safe", substring = true).assertExists()
        onNodeWithText("Sam Gamgee").assertExists()
        onNodeWithText("Ready to help").assertExists()
        onNodeWithText("No requests at the moment").assertExists()
    }

    @Test
    fun everyLinkOpensItsOwnerConsolePage() = page(troubled, height = 2200) {
        val links = listOf(
            "securityVerifyPassword" to OwnerConsolePage.SecurityOverview,
            "securityChangePassword" to OwnerConsolePage.ChangePassword,
            "securityRecoveryEmail" to OwnerConsolePage.SecurityOverview,
            "securityRecoveryPhrase" to OwnerConsolePage.PasswordRecovery,
            "securityTrustedPeople" to OwnerConsolePage.PasswordRecovery,
            "securityApprove" to OwnerConsolePage.ReleaseShards,
            "securityAttentionRecoveryNeedsLogin" to OwnerConsolePage.LogInAgain,
            "securityAttentionRecoveryEmailNotVerified" to OwnerConsolePage.SecurityOverview,
            "securityAttentionRecoveryNotPossible" to OwnerConsolePage.PasswordRecovery,
            "securityAttentionPhraseNeverStored" to OwnerConsolePage.PasswordRecovery,
        )
        links.forEach { (tag, _) -> tap(tag) }
        assertEquals(links.map { it.second }, opened)
    }

    @Test
    fun whatNeedsAttentionListsEveryProblem() {
        for (dark in listOf(false, true)) page(troubled, dark = dark, height = 2200) {
            shot("troubled-${if (dark) "dark" else "light"}")
            onNodeWithText("What needs attention").assertExists()
            listOf(
                SecurityHint.FriendWaiting, SecurityHint.RecoveryNeedsLogin, SecurityHint.RecoveryNotPossible,
                SecurityHint.RecoveryEmailNotVerified, SecurityHint.PhraseNeverStored,
            ).forEach { onNodeWithTag("securityAttention${it.name}").assertExists() }
            onNodeWithText("Help others recover (1)").assertExists()
            onNodeWithText("Not connected to you, so they can't help you recover").assertExists()
        }
    }

    @Test
    fun aRequestIsRejectedOnceWhileItRuns() {
        page(troubled, height = 2200) {
            tap("securityReject")
            assertEquals(listOf<SecurityUiAction>(SecurityUiAction.RejectClicked(samsRequest)), actions)
        }
        page(troubled.copy(rejecting = setOf(samsRequest.shardId)), height = 2200) {
            onNodeWithText("Rejecting…").assertExists()
            onNodeWithTag("securityReject").assertIsNotEnabled()
            onNodeWithTag("securityApprove").assertIsNotEnabled()
        }
    }

    @Test
    fun tryingAgainKeepsTheCardAndSaysItIsChecking() = page(healthySecurity.copy(recheckFailure = FailureReason.Quoted("No answer."), isChecking = true)) {
        onNodeWithText("Couldn't check your security").assertExists()
        onNodeWithTag("securityCheckAgain").assertIsNotEnabled()
        onNodeWithText("Recovery is safe", substring = true).assertExists()
    }

    @Test
    fun aVerdictFromBeforeTheTrustedPeopleChangedIsNotShown() {
        val changed = healthyRecovery.copy(
            configurationUpdated = daysAgo(0),
            recoveryRisk = healthyRecovery.recoveryRisk!!.copy(
                isRecoverable = false, riskLevel = RecoveryRiskLevel.Critical,
                players = healthyRecovery.recoveryRisk!!.players.map { it.copy(isValid = false) },
            ),
        )
        page(healthySecurity.copy(recovery = Checked.Answer(changed))) {
            onNodeWithText("Recovery status unknown").assertExists()
            onNodeWithText("Not verified yet").assertExists()
            onNodeWithText("Recovery isn't possible", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun nothingShowsUntilThePageIsWhole() {
        page(healthySecurity.copy(requests = Checked.Checking)) {
            onNodeWithTag("pageLoading").assertExists()
            onNodeWithTag("securityVerifyPassword").assertDoesNotExist()
        }
    }

    @Test
    fun aFailedCheckSaysSoAndNeverLooksHealthy() {
        val refused = Checked.Failed(FailureReason.Quoted("Your Homebase server doesn't let the app check this yet."))
        page(SecurityUiState(identity = FRODO, recovery = refused, requests = refused, monthlyReport = refused)) {
            shot("not-checked")
            onNodeWithText("Couldn't check your security").assertExists()
            onNodeWithText("What needs attention").assertDoesNotExist()
            onNodeWithText("No requests at the moment").assertDoesNotExist()
            onNodeWithText("Recovery is safe", substring = true).assertDoesNotExist()
            assertEquals(6, onAllNodesWithText("Couldn't be checked").fetchSemanticsNodes().size)
            onNodeWithTag("securityMonthlyReport").assertIsNotEnabled()
            tap("securityOpenRequests")
            assertEquals(listOf(OwnerConsolePage.ReleaseShards), opened, "a friend can still be helped")
            tap("securityCheckAgain")
            assertEquals(listOf<SecurityUiAction>(SecurityUiAction.CheckAgainClicked), actions)
        }
    }

    @Test
    fun theMonthlyReportTurnsOff() = page(healthySecurity) {
        tap("securityMonthlyReport")
        assertEquals(listOf<SecurityUiAction>(SecurityUiAction.MonthlyReportChanged(false)), actions)
    }

    @Test
    fun aRecoveryRequestNotificationOpensTheRequests() = page(troubled, height = 500, helpOthers = true) {
        val top = onNodeWithTag("securityHelpOthers").fetchSemanticsNode().boundsInRoot
        assertEquals(true, top.height > 0 && top.top < 500, "$top")
    }

    @Test
    fun aLaterCheckLeavesThePageWhereTheOwnerScrolled() {
        var state by mutableStateOf(troubled.copy(isChecking = true))
        runDesktopComposeUiTest(width = 412, height = 500) {
            setTestLocale("en-US")
            setContent {
                KoinIsolatedContext(koin) {
                    HomebaseTheme(updatesSystemChrome = false) {
                        SecurityUi(state, onAction = {}, onOpenPage = {}, onBackClick = {}, helpOthers = true)
                    }
                }
            }
            state = troubled
            waitForIdle()
            onNodeWithTag("securityHelpOthers").assertIsDisplayed()

            onNodeWithTag("securityAttentionFriendWaiting").performScrollTo()
            state = troubled.copy(isChecking = true)
            waitForIdle()
            state = troubled
            waitForIdle()
            onNodeWithTag("securityAttentionFriendWaiting").assertIsDisplayed()
        }
    }
}

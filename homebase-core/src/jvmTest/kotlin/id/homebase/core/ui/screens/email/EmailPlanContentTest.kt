package id.homebase.core.ui.screens.email

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.mail.MailAppHealth
import id.homebase.api.client.mail.MailAppStatus
import id.homebase.api.client.mail.MailHealthSeverity
import id.homebase.api.client.mail.MailboxStatusResult
import id.homebase.api.client.storage.HostingProvider
import id.homebase.core.ui.screens.email.components.EmailHomeContent
import id.homebase.core.ui.screens.email.components.EmailPlanContent
import id.homebase.core.ui.screens.email.components.EmailPlanNotice
import id.homebase.core.ui.theme.HomebaseTheme
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

@OptIn(ExperimentalTestApi::class)
class EmailPlanContentTest {
    private val raven = HostingProvider("Raven Hosting", "https://invites.example.com/upgrade?id=frodo.dotyou.cloud")
    private val receiving = EmailLostNotice.StillReceiving(Instant.parse("2027-01-28T12:00:00Z"))
    private val opened = mutableListOf<String>()
    private val originalLocale = Locale.getDefault()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.US)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(originalLocale)

    private fun shows(content: @Composable () -> Unit, test: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent { HomebaseTheme(darkTheme = false, updatesSystemChrome = false) { content() } }
        waitForIdle()
        test()
    }

    private fun ComposeUiTest.bothButtonsOpenTheProvider() {
        onNodeWithText("Verify for free").performClick()
        onNodeWithText("See plans").performClick()
        runOnIdle { assertEquals(listOf(raven.verifyUrl, raven.upgradeUrl), opened.toList<String?>()) }
    }

    private fun ComposeUiTest.asksTheHostWithNoButtons(ask: String = "Ask whoever runs your server to turn it on.") {
        onNodeWithText(ask).assertExists()
        onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun thePlanScreenOffersToVerifyOrUpgradeWithTheirOwnAddress() =
        shows({ EmailPlanContent("mail@frodo.dotyou.cloud", raven, opened::add) }) {
            onNodeWithText("Your plan doesn't include email").assertExists()
            onNodeWithText("Get an address at your own identity, like mail@frodo.dotyou.cloud.").assertExists()
            onNodeWithText("Verify with a card for free, or choose a bigger plan.").assertExists()
            bothButtonsOpenTheProvider()
        }

    @Test
    fun withNoProviderThePlanScreenOnlyExplains() =
        shows({ EmailPlanContent("mail@frodo.dotyou.cloud", null, opened::add) }) {
            onNodeWithText("Verify with a card for free, or choose a bigger plan.").assertDoesNotExist()
            asksTheHostWithNoButtons()
        }

    @Test
    fun whileMailStillArrivesTheNoticeSaysUntilWhen() = shows({ EmailPlanNotice(receiving, raven, opened::add) }) {
        onNodeWithText("You can't send email anymore.").assertExists()
        onNodeWithText("You'll still receive mail until January 28.").assertExists()
        onNodeWithText("Verify or upgrade to keep your email.").assertExists()
        bothButtonsOpenTheProvider()
    }

    @Test
    fun afterTheEndTheNoticeSaysMailIsTurnedAway() = shows({ EmailPlanNotice(EmailLostNotice.Off, raven, opened::add) }) {
        onNodeWithText("Your email is off.").assertExists()
        onNodeWithText("New mail is being turned away. You can still read your old mail.").assertExists()
        onNodeWithText("Verify or upgrade to turn it back on.").assertExists()
        bothButtonsOpenTheProvider()
    }

    @Test
    fun withNoProviderTheNoticesOnlyExplain() {
        shows({ EmailPlanNotice(receiving, null, opened::add) }) {
            asksTheHostWithNoButtons("Ask whoever runs your server to keep your email on.")
        }
        shows({ EmailPlanNotice(EmailLostNotice.Off, null, opened::add) }) { asksTheHostWithNoButtons() }
    }

    @Test
    fun onceEmailIsOffTheHomeDoesNotSayAllIsWell() {
        for (off in listOf(false, true)) {
            shows({ Home(isOff = off) }) {
                val cards = if (off) 0 else 1
                onAllNodesWithText("Your email server is running").assertCountEquals(cards)
                onAllNodesWithText("Your email setup is correct").assertCountEquals(cards)
                onNodeWithText("mail@frodo.dotyou.cloud").assertExists()
                onNodeWithText("Email secrets").assertExists()
            }
        }
    }

    @Composable
    private fun Home(isOff: Boolean) = EmailHomeContent(
        status = MailAppStatus(tenantMailEnabled = true, mailboxProvisioned = true, activated = true, primaryEmailAddress = "mail@frodo.dotyou.cloud"),
        mailbox = MailboxStatusResult(available = true),
        onOpenSecrets = {}, onOpenThunderbirdSetup = {}, onRefresh = {}, onOpenMailClient = {}, isRefreshing = false,
        health = MailAppHealth(tenantMailEnabled = true, activated = true, severity = MailHealthSeverity.Ok),
        isCheckingHealth = false, healthUnavailable = false, onCheckHealth = {}, onCopy = {}, onOpenOwnerConsole = {}, onOpenOwnerDnsSettings = {},
        isOff = isOff,
    )
}

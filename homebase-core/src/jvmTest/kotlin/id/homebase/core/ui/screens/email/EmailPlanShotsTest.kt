package id.homebase.core.ui.screens.email

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import id.homebase.api.client.mail.MailAppHealth
import id.homebase.api.client.mail.MailAppStatus
import id.homebase.api.client.mail.MailHealthSeverity
import id.homebase.api.client.mail.MailboxStatusResult
import id.homebase.api.client.storage.HostingProvider
import id.homebase.core.ui.screens.email.components.EmailHomeContent
import id.homebase.core.ui.screens.email.components.EmailPlanContent
import id.homebase.core.ui.screens.email.components.EmailPlanNotice
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.email_label
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Instant
import org.jetbrains.compose.resources.stringResource

/** Renders the plan screen and both notices to PNGs under CARD_SHOTS_DIR for design review. */
@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class EmailPlanShotsTest {
    private val outDir: File? = System.getenv("CARD_SHOTS_DIR")?.let(::File)?.also { it.mkdirs() }
    private val originalLocale = Locale.getDefault()

    private class Size(val name: String, val width: Int, val height: Int, val fontScale: Float = 1f)

    private val phone = Size("phone", 393, 800)
    private val sizes = listOf(phone, Size("desktop", 1120, 800), Size("small-phone-large-text", 360, 640, fontScale = 1.8f))
    private val raven = HostingProvider("Raven Hosting", "https://invites.example.com/upgrade?id=frodo.dotyou.cloud")
    private val receiving = EmailLostNotice.StillReceiving(Instant.parse("2027-01-28T12:00:00Z"))

    private val screens = mapOf<String, @Composable () -> Unit>(
        "plan" to { EmailPlanContent("mail@frodo.dotyou.cloud", raven, {}) },
        "plan-no-provider" to { EmailPlanContent("mail@frodo.dotyou.cloud", null, {}) },
        "lost-receiving" to { Home(receiving, raven) },
        "lost-off" to { Home(EmailLostNotice.Off, raven) },
        "lost-receiving-no-provider" to { Home(receiving, null) },
        "lost-off-no-provider" to { Home(EmailLostNotice.Off, null) },
    )

    @BeforeTest
    fun english() = Locale.setDefault(Locale.US)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(originalLocale)

    @Test
    fun everyStateRendersAtEverySize() {
        for ((name, screen) in screens) for (size in sizes) for (dark in listOf(false, true)) {
            render("$name-${size.name}-${if (dark) "dark" else "light"}", size, dark, screen)
        }
    }

    private fun render(name: String, size: Size, dark: Boolean, screen: @Composable () -> Unit) =
        runDesktopComposeUiTest(width = (size.width * SCALE).toInt(), height = (size.height * SCALE).toInt()) {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(SCALE, size.fontScale)) {
                    HomebaseTheme(darkTheme = dark, updatesSystemChrome = false) {
                        Scaffold(topBar = { TopAppBar(title = { Text(stringResource(MR.string.email_label)) }) }) { padding ->
                            Box(Modifier.padding(padding)) { screen() }
                        }
                    }
                }
            }
            waitForIdle()
            save(name)
            if (size.fontScale > 1f && name.startsWith("plan-small")) {
                onNodeWithText("See plans").performScrollTo().assertIsDisplayed()
                save("$name-scrolled")
            }
        }

    private fun ComposeUiTest.save(name: String) {
        val image = onAllNodes(isRoot()).onFirst().captureToImage()
        assertTrue(image.width > 0 && image.height > 0)
        outDir?.let { ImageIO.write(image.toAwtImage(), "png", File(it, "$name.png")) }
    }

    @Composable
    private fun Home(notice: EmailLostNotice, provider: HostingProvider?) = EmailHomeContent(
        status = MailAppStatus(tenantMailEnabled = true, mailboxProvisioned = true, activated = true, primaryEmailAddress = "mail@frodo.dotyou.cloud"),
        mailbox = MailboxStatusResult(available = true, inboxUnread = 3),
        onOpenSecrets = {}, onOpenThunderbirdSetup = {}, onRefresh = {}, onOpenMailClient = {}, isRefreshing = false,
        health = MailAppHealth(tenantMailEnabled = true, activated = true, severity = MailHealthSeverity.Ok),
        isCheckingHealth = false, healthUnavailable = false, onCheckHealth = {}, onCopy = {}, onOpenOwnerConsole = {}, onOpenOwnerDnsSettings = {},
        isOff = notice == EmailLostNotice.Off,
        notice = { EmailPlanNotice(notice, provider, {}) },
    )

    private companion object {
        const val SCALE = 2f
    }
}

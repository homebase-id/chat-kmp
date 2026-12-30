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
import id.homebase.core.ui.screens.email.components.EmailPlanContent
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
import org.jetbrains.compose.resources.stringResource

/** Renders the plan screen and both notices to PNGs under CARD_SHOTS_DIR for design review. */
@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class EmailPlanShotsTest {
    private val outDir: File? = System.getenv("CARD_SHOTS_DIR")?.let(::File)?.also { it.mkdirs() }
    private val originalLocale = Locale.getDefault()

    private class Size(val name: String, val width: Int, val height: Int, val fontScale: Float = 1f)

    private val sizes = listOf(Size("phone", 393, 800), Size("desktop", 1120, 800), Size("small-phone-large-text", 360, 640, fontScale = 1.8f))

    private val screens = mapOf<String, @Composable () -> Unit>(
        "plan" to { EmailPlanContent("mail@frodo.dotyou.cloud", raven, false, {}, {}) },
        "plan-no-provider" to { EmailPlanContent("mail@frodo.dotyou.cloud", EmailOffer.AskHost, false, {}, {}) },
        "plan-unread" to { EmailPlanContent("mail@frodo.dotyou.cloud", EmailOffer.Unread, false, {}, {}) },
        "lost-receiving-unread" to { LostEmailHome(receiving, EmailOffer.Unread) },
        "lost-receiving" to { LostEmailHome(receiving, raven) },
        "lost-off" to { LostEmailHome(EmailLostNotice.Off, raven) },
        "lost-receiving-no-provider" to { LostEmailHome(receiving, EmailOffer.AskHost) },
        "lost-off-no-provider" to { LostEmailHome(EmailLostNotice.Off, EmailOffer.AskHost) },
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
            if (name.startsWith("plan-small")) {
                onNodeWithText("See plans").performScrollTo().assertIsDisplayed()
                save("$name-scrolled")
            }
        }

    private fun ComposeUiTest.save(name: String) {
        val image = onAllNodes(isRoot()).onFirst().captureToImage()
        assertTrue(image.width > 0 && image.height > 0)
        outDir?.let { ImageIO.write(image.toAwtImage(), "png", File(it, "$name.png")) }
    }

    private companion object {
        const val SCALE = 2f
    }
}

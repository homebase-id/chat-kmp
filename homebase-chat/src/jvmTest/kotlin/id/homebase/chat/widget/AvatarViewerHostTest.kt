package id.homebase.chat.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.media.subsample.SubSamplingImageSource
import id.homebase.core.ui.ViewerPresence
import id.homebase.core.ui.theme.HomebaseTheme
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import sun.misc.Unsafe
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AvatarViewerHostTest {

    @BeforeTest
    fun startDi() {
        stopKoin()
        startKoin {
            modules(
                module {
                    single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
                    // Only held by the zoom image, which has no file to load here.
                    single {
                        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
                        unsafe.allocateInstance(HomebaseImageLoader::class.java) as HomebaseImageLoader
                    }
                },
            )
        }
    }

    @AfterTest
    fun stopDi() = stopKoin()

    private fun backdropIsTheSurface(dark: Boolean) = runComposeUiTest {
        var surface = Color.Unspecified
        setContent {
            HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                surface = MaterialTheme.colorScheme.surface
                AvatarViewerHost(SubSamplingImageSource.LocalFile("no-such-file.jpg"), title = "Sam", onClose = {}) { _, _ -> }
            }
        }
        waitForIdle()
        val image = onRoot().captureToImage().toAwtImage()
        assertEquals(surface.toArgb(), image.getRGB(2, image.height - 2))
    }

    // The system's bars are drawn for the theme: on any other backdrop their icons don't read.
    @Test
    fun `the backdrop is the theme's surface down to the bottom edge, light`() = backdropIsTheSurface(dark = false)

    @Test
    fun `the backdrop is the theme's surface down to the bottom edge, dark`() = backdropIsTheSurface(dark = true)

    // A tall profile photo flies over the bar's place: a bar there before it lands shows through, vanishes, then returns.
    @Test
    fun `the bar comes in once the photo has landed and goes at once on closing`() = runComposeUiTest {
        var avatar by mutableStateOf<SubSamplingImageSource?>(null)
        mainClock.autoAdvance = false
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                AvatarViewerHost(avatar, title = "Sam", onClose = {}) { _, _ -> }
            }
        }
        mainClock.advanceTimeByFrame()
        avatar = SubSamplingImageSource.LocalFile("no-such-file.jpg")
        repeat(3) {
            mainClock.advanceTimeByFrame()
            onAllNodesWithText("Sam").assertCountEquals(0)
        }
        mainClock.advanceTimeBy(3_000)
        onNodeWithText("Sam").assertIsDisplayed()
        avatar = null
        repeat(3) {
            mainClock.advanceTimeByFrame()
            onAllNodesWithText("Sam").assertCountEquals(0)
        }
    }

    @Test
    fun `an open avatar viewer has the bottom inset left to it`() = runComposeUiTest {
        var avatar by mutableStateOf<SubSamplingImageSource?>(SubSamplingImageSource.LocalFile("no-such-file.jpg"))
        setContent {
            HomebaseTheme(darkTheme = false) { AvatarViewerHost(avatar, title = "Sam", onClose = { avatar = null }) { _, _ -> } }
        }
        waitForIdle()
        assertTrue(ViewerPresence.open.value)

        avatar = null
        waitForIdle()
        assertFalse(ViewerPresence.open.value)
    }
}

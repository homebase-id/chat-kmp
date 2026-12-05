package id.homebase.chat.widget

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class)
class AvatarViewerHostTest {

    @BeforeTest
    fun startDi() {
        startKoin {
            modules(
                module {
                    single<ImageLoader> { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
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

package id.homebase.photobase.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.photobase.gallery.GalleryLayout
import id.homebase.photobase.gallery.LibraryDays
import id.homebase.photobase.gallery.galleryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class)
class GalleryViewerArrowKeysTest {
    private val day = 20_000
    private val photos = List(3) { galleryItem() }
    private val loaded = mapOf(day to photos)
    private val layout = GalleryLayout(LibraryDays(intArrayOf(day), intArrayOf(photos.size)), newestFirst = true)

    private val koin = koinApplication {
        modules(module {
            single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
            single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
        })
    }

    /** The viewer on the first photo, opening each photo it settles on as the view model would. */
    private fun ComposeUiTest.showViewer(direction: LayoutDirection = LayoutDirection.Ltr): () -> Int {
        val opened = mutableStateOf(photos[0].fileId)
        setContent {
            KoinIsolatedContext(koin) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    SharedTransitionLayout {
                        AnimatedVisibility(visible = true) {
                            Box(Modifier.size(400.dp, 800.dp)) {
                                GalleryViewer(
                                    openedFileId = opened.value,
                                    layout = layout,
                                    loaded = loaded,
                                    onAction = { if (it is PhotoGalleryUiAction.Open) opened.value = it.item.fileId },
                                    onMoveToBin = null,
                                    heart = null,
                                    onUnreadPage = {},
                                    sharedTransitionScope = this@SharedTransitionLayout,
                                    animatedVisibilityScope = this@AnimatedVisibility,
                                )
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        return { photos.indexOfFirst { it.fileId == opened.value } }
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun arrowsTurnToTheNextAndPreviousPhoto() = runComposeUiTest {
        val shown = showViewer()
        press(Key.DirectionRight)
        assertEquals(1, shown())
        press(Key.DirectionRight)
        assertEquals(2, shown())
        press(Key.DirectionLeft)
        assertEquals(1, shown())
    }

    @Test
    fun arrowsFollowRtlDirection() = runComposeUiTest {
        val shown = showViewer(LayoutDirection.Rtl)
        press(Key.DirectionLeft)
        assertEquals(1, shown())
        press(Key.DirectionRight)
        assertEquals(0, shown())
    }
}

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
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.video.VideoPreloadService
import id.homebase.api.video.VideoPreloader
import id.homebase.api.video.videoAccess
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import okio.FileSystem
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.photobase.gallery.GalleryLayout
import id.homebase.photobase.gallery.LibraryDays
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.photobase.gallery.galleryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class)
class GalleryViewerArrowKeysTest {
    private val day = 20_000
    private val photos = List(3) { galleryItem() }

    private val scope = CoroutineScope(SupervisorJob())
    private val koin = koinApplication {
        modules(module {
            single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
            single { LocalAttachmentContextStore(EventBus(), scope) }
            single { HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }) }
            single { CredentialsManager() }
            single<FileOperationsProvider> { OkioFileOperationsProvider(FileSystem.SYSTEM, System.getProperty("java.io.tmpdir")) }
            single { DriveFileProviderCached(get(), get(), get()) }
            single { DriveFileProvider(get(), get(), get()) }
            single { PayloadReader(get(), PeerFileByGlobalTransitProvider(get(), get(), DriveFileHttpProvider(get(), get()), get()), get()) }
            single { VideoPreloader({ get<PayloadReader>().videoAccess(it.location) }, get()) }
            single { VideoPreloadService(get()) }
        })
    }

    @AfterTest
    fun tearDown() {
        koin.close()
        scope.cancel()
    }

    private fun ComposeUiTest.showViewer(
        direction: LayoutDirection = LayoutDirection.Ltr,
        loaded: Map<Int, List<PhotoGalleryItem>> = mapOf(day to photos),
        layout: GalleryLayout = GalleryLayout(LibraryDays(intArrayOf(day), intArrayOf(photos.size)), newestFirst = true),
    ): () -> Int? {
        val opened = mutableStateOf(loaded.getValue(layout.locate(0).first)[0].fileId)
        val unread = mutableStateOf<Pair<Int, Int>?>(null)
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
                                    onUnreadPage = { unread.value = it },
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
        return { unread.value?.let { layout.photoOf(it.first, it.second) } ?: layout.photoOf(opened.value, loaded) }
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

    @Test
    fun arrowsTurnAcrossDaysNotReadYet() = runComposeUiTest {
        val days = intArrayOf(40, 30, 20, 10)
        val shown = showViewer(
            loaded = mapOf(40 to photos.take(1)),
            layout = GalleryLayout(LibraryDays(days, IntArray(days.size) { 1 }), newestFirst = true),
        )
        repeat(3) { press(Key.DirectionRight) }
        assertEquals(3, shown())
    }

    private fun video() = galleryItem().copy(payload = PayloadDescriptor(key = "photo_main", contentType = "video/mp4"))

    @Test
    fun arrowsTurnFromAVideoItOpensOn() = runComposeUiTest {
        val shown = showViewer(loaded = mapOf(day to listOf(video()) + photos.take(2)))
        press(Key.DirectionRight)
        assertEquals(1, shown())
    }

    @Test
    fun arrowsTurnOnceAPhotoIsNoLongerNearby() = runComposeUiTest {
        val items = listOf(photos[0], video(), video(), photos[1])
        val shown = showViewer(
            loaded = mapOf(day to items),
            layout = GalleryLayout(LibraryDays(intArrayOf(day), intArrayOf(items.size)), newestFirst = true),
        )
        repeat(3) { press(Key.DirectionRight) }
        assertEquals(3, shown())
    }
}
